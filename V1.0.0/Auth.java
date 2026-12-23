/*
 * 文件级说明：Auth.java（账户认证与会话管理）
 * <p>
 * 【作用】本文件实现四件事：密码的安全存储与校验、账户数据的 JSON 持久化、
 * 登录会话（令牌）的创建与校验、按 IP 的登录失败限流；此外还附带一个服务运行
 * 时长统计器。所有功能都只依赖 JDK 自带类库，没有使用 Spring、数据库或第三方加密库。
 * <p>
 * 【在项目中的位置】本文件位于 e:/ProgramFile/Java/Test 根目录，属于“默认包”
 * （没有 package 声明），是 Java 版设备共享服务的基础模块之一。项目里同目录的
 * 其他文件通过 {@code Auth.xxx} 的形式引用它。
 * <p>
 * 【主要类与方法概览】
 * <ul>
 *   <li>Auth：最外层类，只放公共常量和私有构造器，相当于一个“命名空间”。</li>
 *   <li>PasswordUtil：PBKDF2-HMAC-SHA256 加盐哈希、密码校验、随机密码、
 *       随机令牌、随机字节、十六进制与字节数组互转。</li>
 *   <li>AccountStore：读写 data/accounts.json，提供用户是否存在、校验密码、
 *       新增用户、重置 admin 密码、修改密码等操作（临时文件 + 原子移动写入）。</li>
 *   <li>Session：一个不可变的会话快照（用户名、角色、IP、是否访客、过期时间）。</li>
 *   <li>SessionManager：内存会话表，令牌到 Session 的映射，支持创建、校验、
 *       按令牌/IP/用户名吊销，以及清理过期会话。</li>
 *   <li>LoginLimiter：按 IP 记录失败时间戳，实现“5 分钟内失败 5 次即拒绝”的滑动窗口。</li>
 *   <li>AuthService：门面（Facade），把账户存储、会话表、限流器组合成一个对象。</li>
 *   <li>UsageTracker：累计服务运行时长，后台线程定期写入 data/usage.json。</li>
 *   <li>formatDuration：把秒数格式化为 HH:MM:SS 与“共x年x月x日”。</li>
 *   <li>ensureCryptoAvailable：探测 JDK 是否提供 SHA-256，供测试调用。</li>
 * </ul>
 * <p>
 * 【与其他文件的关系】
 * <ul>
 *   <li>Server.java：启动时创建 {@code Auth.AuthService} 与 {@code Auth.UsageTracker}，
 *       并在每个 HTTP 请求处理线程中调用 authenticate、sessions.validate 等方法。</li>
 *   <li>Json.java：提供 JSON 解析与序列化，AccountStore 和 UsageTracker 靠它读写文件。</li>
 *   <li>Config.java：决定数据目录 dataDir，账户文件与时长文件都放在该目录下。</li>
 *   <li>TestSuite.java：直接调用本文件的静态方法和内部类做单元测试。</li>
 *   <li>QrCode.java：复用 PasswordUtil.randomBytes 生成二维码中的随机令牌。</li>
 *   <li>ConsoleFrame.java：调用 Auth.formatDuration 在界面上显示运行时长。</li>
 * </ul>
 * <p>
 * 【阅读建议】按“常量 -&gt; PasswordUtil -&gt; AccountStore -&gt; Session -&gt;
 * SessionManager -&gt; LoginLimiter -&gt; AuthService -&gt; UsageTracker -&gt;
 * formatDuration”的顺序阅读。每个类的 Javadoc 说明它解决什么问题、是否线程安全，
 * 方法体内的注释逐行解释具体写法。
 * <p>
 * 【安全要点回顾】密码只保存哈希；校验用恒定时间比较；令牌用安全随机数生成；
 * 登录失败按 IP 限流。任何一条被破坏都会削弱整套认证，因此代码中相关细节都加了说明。
 */
// ===== 导入区：下面按用途分组说明每个 import 来自哪个包、为什么需要它 =====

// java.io：传统 IO 的异常类型。IOException 是受检异常，必须捕获或声明抛出
import java.io.IOException;
// java.nio.charset：字符集常量，保证读写文件统一使用 UTF-8，避免中文乱码
import java.nio.charset.StandardCharsets;
// java.nio.file：NIO.2 的路径与文件 API（Path、Files），比老的 java.io.File 更现代
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
// java.security：SHA-256 摘要、安全随机数、恒定时间比较
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
// java.util：集合框架（List、Map、ArrayList、LinkedHashMap）与 Base64 编解码
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
// java.util.concurrent：并发容器与原子类，供多线程的服务器使用
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
// javax.crypto：JDK 自带的密钥派生 API，PBKDF2 的实现就在这里
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * 账户认证与会话管理（对应 Python 项目的 auth.py）
 * ================================================
 * 本文件包含四块内容：
 *   1. PasswordUtil —— PBKDF2-HMAC-SHA256 加盐哈希、随机密码、随机令牌
 *   2. AccountStore —— data/accounts.json 的读写（原子写入）
 *   3. SessionManager —— 服务端内存会话表（令牌 -> 用户名/角色/IP）
 *   4. AuthService —— 把账户、会话、登录限流聚合在一起
 *
 * 安全要点：
 *   - 密码永不明文落盘，只保存 "pbkdf2_sha256$迭代次数$盐$哈希"
 *   - 校验使用 MessageDigest.isEqual 恒定时间比较，防止计时侧信道
 *   - 会话令牌由 SecureRandom 生成，256 位随机，无法猜测
 *   - 同一 IP 5 分钟内失败 5 次即锁定 5 分钟
 * <p>
 * 除上述四块内容外，本文件还包含 Session（会话快照）、LoginLimiter（失败限流）、
 * UsageTracker（运行时长统计）以及两个工具方法 formatDuration / ensureCryptoAvailable。
 * <p>
 * 设计要点：外层类声明为 final 且构造器为 private，因此没有人能创建 Auth 的实例。
 * 它只充当“命名空间”，真正的功能都由 static 嵌套类提供。嵌套类也都声明为
 * static final，意味着它们不需要外层实例即可使用，写法上等同于普通顶层类，
 * 只是名字被放在 Auth 内部（例如 Auth.PasswordUtil）。
 * <p>
 * 线程安全总览：AccountStore 用 synchronized 保护内存数据；SessionManager 使用
 * ConcurrentHashMap 与 AtomicLong；LoginLimiter 对每个 IP 的列表单独加锁；
 * UsageTracker 用 synchronized 加 volatile。因此这些对象可以被 HTTP 服务的
 * 多个工作线程共享。
 */
public final class Auth {

    /** 密码哈希算法标识，写在哈希串第一段。以后若更换算法，可据此识别旧格式。 */
    public static final String ALGORITHM = "pbkdf2_sha256";

    /**
     * PBKDF2 的迭代次数。
     * <p>
     * 数字中间的下划线只是可读性分隔符，{@code 260_000} 就是 260000。
     * 迭代次数越大，单次校验越慢，暴力破解成本越高；260000 是兼顾安全与登录耗时的取值。
     */
    public static final int ITERATIONS = 260_000;

    /** 每个密码使用的随机盐字节数：16 字节 = 128 位。盐无需保密，但每个账户必须不同。 */
    public static final int SALT_BYTES = 16;

    /**
     * 会话有效期，单位毫秒，值为 12 小时。
     * <p>
     * 写法 {@code 12L * 3600 * 1000} 中的 L 表示 long 字面量，避免先按 int 计算再溢出；
     * 3600 是一小时的秒数，1000 是每秒的毫秒数。
     */
    public static final long SESSION_TTL_MS = 12L * 3600 * 1000;

    /** 同一 IP 在统计窗口内允许的最大登录失败次数，达到后暂时拒绝该 IP 登录。 */
    public static final int LOGIN_MAX_FAILS = 5;

    /** 登录失败统计的滑动窗口长度，单位毫秒，值为 5 分钟。 */
    public static final long LOGIN_WINDOW_MS = 5L * 60 * 1000;

    /** 密码最小长度，单位是字符（char）个数。服务器注册/改密时会用它做校验。 */
    public static final int PASSWORD_MIN_LEN = 8;

    /** 密码最大长度，防止超长输入让 PBKDF2 计算过久（一种拒绝服务攻击）。 */
    public static final int PASSWORD_MAX_LEN = 64;

    /** 首次启动自动生成的 admin 初始密码长度。太短不安全，太长不好抄写。 */
    public static final int INITIAL_ADMIN_PASSWORD_LEN = 10;

    /**
     * 私有构造器：显式禁止外部 {@code new Auth()}。
     * <p>
     * 本类只有静态成员，实例化没有意义。把构造器写成 private 是 Java 中实现
     * “工具类/常量类”的标准做法；如果不写，编译器会自动生成一个 public 空构造器。
     */
    private Auth() {
    }

    // ==================================================================
    // 1. 密码与随机数
    // ==================================================================

    /**
     * 密码与随机数工具类。
     * <p>
     * 职责：把明文密码变成可以安全落盘的哈希串；校验用户输入；生成随机密码、
     * 随机令牌和随机字节；在十六进制字符串与字节数组之间转换。
     * <p>
     * 线程安全：全部是静态方法，唯一的共享状态是 final 的 SecureRandom。
     * SecureRandom 本身线程安全，因此可以被多个请求线程同时调用。
     */
    public static final class PasswordUtil {
        /**
         * 密码学安全的随机数生成器。
         * <p>
         * 与 {@code Math.random()} 或 {@code java.util.Random} 不同，SecureRandom
         * 使用操作系统提供的熵源，输出不可预测，适合生成盐、密码和会话令牌。
         */
        private static final SecureRandom RANDOM = new SecureRandom();

        /** 小写字母表：生成随机密码时从中取一个字符，保证密码含小写字母。 */
        private static final String LOWER = "abcdefghijklmnopqrstuvwxyz";

        /** 大写字母表：保证密码含大写字母。 */
        private static final String UPPER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";

        /** 数字字符表：保证密码含数字。 */
        private static final String DIGITS = "0123456789";

        /**
         * 特殊字符表：保证密码含符号。
         * <p>
         * 这些字符在正则表达式里有特殊含义，但这里只当作普通字符串使用，无需转义。
         */
        private static final String SPECIAL = "!@#$%^&*()-_=+";

        /** 全部可用字符的并集，用于填充密码中除“每类各一个”之外的剩余位置。 */
        private static final String POOL = LOWER + UPPER + DIGITS + SPECIAL;

        /**
         * 私有构造器：本类只提供静态方法，不允许创建实例。
         */
        private PasswordUtil() {
        }

        /**
         * 对密码做加盐哈希，返回可直接保存到 JSON 的字符串。
         * <p>
         * 返回格式为 {@code pbkdf2_sha256$迭代次数$盐的十六进制$派生密钥的十六进制}。
         * 把算法名和参数一起存下来，将来调整迭代次数时，旧密码仍然能按旧参数校验。
         *
         * @param password 明文密码，不能为 null（否则调用 toCharArray 会抛 NullPointerException）
         * @return 形如 pbkdf2_sha256$260000$...$... 的哈希串
         */
        public static String hashPassword(String password) {
            // 第 1 步：准备 16 字节的盐数组，此时元素全是 0
            byte[] salt = new byte[SALT_BYTES];
            // 用安全随机数填满整个数组；同一个密码每次得到的盐都不同
            RANDOM.nextBytes(salt);
            // 第 2 步：用 PBKDF2 派生 256 位（32 字节）密钥。
            // toCharArray() 会把 String 复制成字符数组；pbkdf2 内部通过 PBEKeySpec.clearPassword()
            // 清掉参数对象里的副本（注意：这里新建的临时 char 数组本身不会被自动清零）
            byte[] dk = pbkdf2(password.toCharArray(), salt, ITERATIONS, 256);
            // 第 3 步：用 $ 作分隔符拼成最终字符串；hex() 把二进制字节转成可读的十六进制
            return ALGORITHM + "$" + ITERATIONS + "$" + hex(salt) + "$" + hex(dk);
        }

        /**
         * 校验明文密码与已保存的哈希是否匹配。
         * <p>
         * 任何格式问题（null、段数不对、算法名不符、十六进制非法、迭代次数不是数字）
         * 都返回 false，而不是抛异常，调用方因此不需要额外写 try/catch。
         *
         * @param password 用户输入的明文密码
         * @param stored   JSON 中保存的哈希串
         * @return 匹配返回 true，否则 false
         */
        public static boolean verifyPassword(String password, String stored) {
            // 防御性判断：任一为 null 都直接判失败，避免后面拆串时抛空指针；
            // 两者都非 null 才进入下面的解析与校验
            if (password == null || stored == null) {
                return false;
            }
            try {
                // split 的参数是“正则表达式”，不是普通字符串：$ 在正则里表示行尾，
                // 必须转义成 \$；而 Java 字符串里反斜杠本身又要写成两个，所以最终是 "\\$"
                String[] parts = stored.split("\\$");
                // 合法格式必须正好四段，且第一段必须等于当前算法名；
                // 不满足就判失败，满足则继续提取迭代次数与盐
                if (parts.length != 4 || !ALGORITHM.equals(parts[0])) {
                    return false;
                }
                // 第二段是迭代次数；Integer.parseInt 遇到非数字会抛 NumberFormatException
                int iterations = Integer.parseInt(parts[1]);
                // 第三、四段是十六进制文本，用 unhex 还原成字节数组
                byte[] salt = unhex(parts[2]);
                byte[] expected = unhex(parts[3]);
                // 用同样的盐和迭代次数重新派生；输出位数由保存的哈希长度反推：
                // 字节数 * 8 = 位数（32 字节 -> 256 位）
                byte[] actual = pbkdf2(password.toCharArray(), salt, iterations,
                        expected.length * 8);
                // 恒定时间比较：无论哪一位不同、在哪一位不同，耗时都基本一样，
                // 防止攻击者通过测量响应时间逐字节推测哈希值（计时侧信道攻击）
                return MessageDigest.isEqual(expected, actual);
            } catch (RuntimeException e) {
                // 捕获所有运行时异常（数字格式错误、十六进制非法等），统一按“校验失败”处理
                return false;
            }
        }

        /**
         * 调用 JDK 的 PBKDF2WithHmacSHA256 实现做密钥派生。
         * <p>
         * PBKDF2 的思路：把密码和盐一起做大量次的 HMAC-SHA256 运算，得到固定长度的密钥。
         * “加盐”让相同密码产生不同结果，“迭代很多次”让暴力猜测变得非常慢。
         *
         * @param password   字符数组形式的密码（用 char[] 而非 String，便于用完后清零）
         * @param salt       随机盐
         * @param iterations 迭代次数，越大越安全也越慢
         * @param bits       期望输出位数（256 表示 32 字节）
         * @return 派生出的密钥字节
         * @throws IllegalStateException 当前 JDK 不支持该算法时抛出（包装了原始受检异常）
         */
        private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int bits) {
            try {
                // 第 1 步：按算法名取得密钥工厂。这是 JDK 自带实现，不需要第三方库
                SecretKeyFactory factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
                // 第 2 步：把密码、盐、迭代次数、输出位数封装成参数对象
                PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, bits);
                try {
                    // 第 3 步：真正执行派生；getEncoded() 取出密钥的原始字节
                    return factory.generateSecret(spec).getEncoded();
                } finally {
                    // 第 4 步：finally 保证无论成功还是抛异常，都清掉 spec 内保存的密码副本
                    spec.clearPassword();
                }
            } catch (Exception e) {
                // getInstance / generateSecret 抛出的是受检异常，这里统一包装成非受检的
                // IllegalStateException，方法签名就不必写 throws，调用方也更省事
                throw new IllegalStateException("当前 JDK 不支持 PBKDF2WithHmacSHA256", e);
            }
        }

        /**
         * 生成随机密码，保证大写、小写、数字、特殊字符各至少出现一次。
         *
         * @param length 期望长度；小于 4 时按 4 处理
         * @return 随机密码
         */
        public static String generatePassword(int length) {
            // 至少 4 位，否则无法同时容纳四类字符
            int len = Math.max(4, length);
            // List 是接口，ArrayList 是具体实现；尖括号里的 Character 是泛型参数，
            // 表示这个列表只能存放 Character 对象；构造器参数 len 是初始容量，可减少扩容次数
            List<Character> chars = new ArrayList<>(len);
            // 先从每个类别中各取一个字符，保证密码复杂度要求一定满足。
            // nextInt(n) 返回 0 到 n-1 的随机整数，charAt 再按下标取字符
            chars.add(LOWER.charAt(RANDOM.nextInt(LOWER.length())));
            chars.add(UPPER.charAt(RANDOM.nextInt(UPPER.length())));
            chars.add(DIGITS.charAt(RANDOM.nextInt(DIGITS.length())));
            chars.add(SPECIAL.charAt(RANDOM.nextInt(SPECIAL.length())));
            // 剩余位置从全字符池中随机挑选。i 从 4 开始，因为前四个位置已经填好
            for (int i = 4; i < len; i++) {
                chars.add(POOL.charAt(RANDOM.nextInt(POOL.length())));
            }
            // Fisher-Yates 洗牌，确保各类字符的位置也随机
            // 从末尾往前遍历：每轮把位置 i 与 [0, i] 中随机一个位置交换，
            // 遍历结束后每种排列出现的概率相等；i 递减到 1 即停，0 号位无需再换
            for (int i = chars.size() - 1; i > 0; i--) {
                // nextInt 的上界不包含，所以要 +1 才能取到 i 本身
                int j = RANDOM.nextInt(i + 1);
                // Collections.swap 是 JDK 提供的集合工具方法，交换 List 中两个下标的元素
                Collections.swap(chars, i, j);
            }
            // StringBuilder 适合在循环里拼接字符串；String 每次相加都会产生新对象
            StringBuilder sb = new StringBuilder(len);
            // 增强 for 循环：依次取出 List 中的每个 Character，自动拆箱成 char 后追加
            for (char c : chars) {
                sb.append(c);
            }
            return sb.toString();
        }

        /**
         * 生成 URL 安全的随机令牌。
         * <p>
         * Base64 把 3 个字节编码成 4 个可打印字符；URL 安全的变体把 + 和 / 换成 - 和 _，
         * 这样令牌可以直接放进 URL 查询参数或 Cookie，不必再做百分号编码。
         *
         * @param bytes 随机字节数，32 字节 = 256 位，足以防止猜测
         * @return 不含等号填充的 Base64 字符串
         */
        public static String randomToken(int bytes) {
            // 第 1 步：分配指定长度的字节数组（元素初始为 0）
            byte[] buf = new byte[bytes];
            // 第 2 步：用安全随机数填满它
            RANDOM.nextBytes(buf);
            // 第 3 步：编码成文本。getUrlEncoder() 使用 URL 安全字母表，
            // withoutPadding() 去掉末尾可能出现的 = 填充字符
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        }

        /**
         * 生成指定长度的安全随机字节数组，供其他模块（如二维码令牌）使用。
         *
         * @param bytes 需要的字节数
         * @return 填满随机字节的新数组
         */
        public static byte[] randomBytes(int bytes) {
            // 分配数组后立即用 SecureRandom 填充，再返回给调用方
            byte[] buf = new byte[bytes];
            RANDOM.nextBytes(buf);
            return buf;
        }

        /**
         * 把字节数组转成小写十六进制字符串，每个字节固定占两个字符。
         *
         * @param bytes 任意字节数组
         * @return 长度为 bytes.length * 2 的十六进制文本
         */
        public static String hex(byte[] bytes) {
            // 每个字节会变成两个十六进制字符，所以初始容量乘 2
            StringBuilder sb = new StringBuilder(bytes.length * 2);
            // 增强 for 循环：从第一个字节遍历到最后一个字节，取完即结束
            for (byte b : bytes) {
                // b 是 byte（有符号，范围 -128 到 127）。先和 0xFF 做按位与，
                // 会把它提升为 int 并变成 0 到 255 的无符号值；
                // 否则负数会被格式化成 ffffffxx 这样错误的长串。
                // %02x 表示至少两位、不足补 0、使用小写十六进制
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        }

        /**
         * 把十六进制字符串还原成字节数组，每两个字符表示一个字节。
         *
         * @param hex 偶数长度的十六进制文本
         * @return 解码后的字节数组
         * @throws IllegalArgumentException 当字符串为 null、长度为奇数或含非法字符时
         */
        public static byte[] unhex(String hex) {
            // 长度为奇数（二进制最低位为 1）时无法两两配对，直接拒绝
            if (hex == null || (hex.length() & 1) != 0) {
                throw new IllegalArgumentException("十六进制字符串非法");
            }
            // 两个字符对应一个字节，所以结果数组长度是字符串长度的一半
            byte[] out = new byte[hex.length() / 2];
            // 每次循环处理两个字符，拼出一个字节；i 从 0 走到 out.length - 1，覆盖整个数组
            for (int i = 0; i < out.length; i++) {
                // Character.digit(c, 16) 把 0-9、a-f、A-F 转成 0-15，非法字符返回 -1
                int hi = Character.digit(hex.charAt(i * 2), 16);
                int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
                // 任一半不是合法十六进制数字就报错
                if (hi < 0 || lo < 0) {
                    throw new IllegalArgumentException("十六进制字符串非法");
                }
                // 高四位左移 4 位腾出低四位，再与低四位按位或，组合成一个 0-255 的值；
                // 强制转换成 byte 时超出 127 的值会变成负数，这正是二进制字节应有的表示
                out[i] = (byte) ((hi << 4) | lo);
            }
            return out;
        }
    }

    // ==================================================================
    // 2. 账户存储
    // ==================================================================

    /**
     * 账户存储：把账户信息保存在一个 JSON 文件里，同时在内存中保留一份 Map。
     * <p>
     * 文件结构示意（accounts 下每个键是用户名，值是该账户的字段）：
     * <pre>
     * {
     *   "version": 1,
     *   "accounts": {
     *     "admin": { "hash": "...", "role": "admin", "must_change_password": true, "created": 1700000000.0 }
     *   }
     * }
     * </pre>
     * <p>
     * 为什么内存里还要有一份：每次登录都读磁盘并解析 JSON 太慢；
     * 内存 Map 负责快速查询，磁盘文件负责重启后数据不丢。
     * <p>
     * 线程安全：所有对 data 的读写都用 {@code synchronized (lock)} 保护。lock 是一个
     * 普通 Object，只作为“锁对象”，这样外部代码无法误锁 this 干扰内部同步。
     * 磁盘写入采用“先写临时文件再原子改名”的策略，避免写到一半崩溃留下半个文件。
     */
    public static final class AccountStore {
        /** 账户文件路径，例如 data/accounts.json。final 表示构造完成后不再改变。 */
        private final Path path;

        /** 专用锁对象。所有访问 data 的代码都必须先拿到这把锁。 */
        private final Object lock = new Object();

        /**
         * 内存中的账户数据。
         * <p>
         * 顶层键有两个：version（版本号）和 accounts（用户名到账户 Map 的映射）。
         * 之所以用 {@code Map<String, Object>} 而不是定义实体类，是为了直接复用
         * Json.java 的通用解析结果，读写都方便。
         * <p>
         * 线程安全：它不是线程安全的 LinkedHashMap，任何读写都必须先持有 lock。
         */
        private final Map<String, Object> data;

        /**
         * 构造账户存储：确保目录存在，然后从磁盘加载数据。
         *
         * @param path accounts.json 的完整路径（必须带有父目录）
         */
        public AccountStore(Path path) {
            this.path = path;
            try {
                // Files.createDirectories 会逐级创建目录，目录已存在时不会报错
                Files.createDirectories(path.getParent());
            } catch (IOException ignored) {
                // 写文件时再报错
            }
            // 加载失败不会抛异常，load() 内部已兜底返回空结构
            this.data = load();
        }

        /**
         * 从磁盘读取并解析账户文件。
         * <p>
         * 文件不存在、内容不是合法 JSON、结构不符合预期时，都返回一个可直接使用的
         * 空结构，保证加载阶段不会因为文件内容问题而抛异常。
         *
         * @return 至少包含 version 和 accounts 两个键的 Map
         */
        private Map<String, Object> load() {
            // LinkedHashMap 会保留键的插入顺序，序列化出的 JSON 字段顺序稳定，便于人阅读
            Map<String, Object> root = new LinkedHashMap<>();
            // 版本号用 Long 而不是 Integer，方便以后扩展
            root.put("version", 1L);
            // 先放入一个空的账户表，后续解析成功再替换
            root.put("accounts", new LinkedHashMap<String, Object>());
            // 文件不存在属于正常情况（第一次运行），直接返回空结构；
            // 存在则继续读取并解析
            if (!Files.exists(path)) {
                return root;
            }
            try {
                // Files.readString 是 Java 11 的便捷方法：一次性读入整个文件并按 UTF-8 解码
                String text = Files.readString(path, StandardCharsets.UTF_8);
                // 交给项目自己的 Json 工具解析成 Map
                Map<String, Object> parsed = Json.parseObject(text);
                // instanceof 模式匹配（Java 16+）：判断类型的同时声明变量 accounts，
                // 如果成立，accounts 已经自动转换成 Map<?, ?>，不用再手写强制转换；
                // 不成立（字段缺失或类型不对）就保留前面放好的空表。
                // Map<?, ?> 中的问号是通配符，表示键和值的类型未知
                if (parsed.get("accounts") instanceof Map<?, ?> accounts) {
                    Map<String, Object> copy = new LinkedHashMap<>();
                    // 遍历 JSON 中的每个账户条目，直到 entrySet 全部取完；
                    // Map.Entry 表示一组“键 + 值”
                    for (Map.Entry<?, ?> e : accounts.entrySet()) {
                        // 只接受值为 Map 的条目，过滤掉格式不对的脏数据
                        if (e.getValue() instanceof Map) {
                            // String.valueOf 把任意对象安全地转成字符串（null 会变成 "null"）
                            copy.put(String.valueOf(e.getKey()), e.getValue());
                        }
                    }
                    // 用清洗后的副本替换默认的空表
                    root.put("accounts", copy);
                }
            } catch (Exception ignored) {
                // 文件损坏时以空账户启动；下次保存会覆盖
            }
            return root;
        }

        /**
         * 取出 accounts 子表（用户名到账户 Map 的映射）。
         *
         * @return 账户映射，永不为 null（load 时已保证存在）
         */
        // @SuppressWarnings("unchecked") 是注解：告诉编译器“这里的未检查转换是有意为之，
        // 不要打印警告”。泛型在运行时会被“类型擦除”，所以这种向下转型无法在运行期验证
        @SuppressWarnings("unchecked")
        private Map<String, Object> accounts() {
            // data.get 的静态类型是 Object，必须强转成 Map<String, Object> 才能按 Map 使用
            return (Map<String, Object>) data.get("accounts");
        }

        /**
         * 取指定用户名的账户 Map。
         *
         * @param username 用户名
         * @return 账户 Map；用户不存在或数据类型不对时返回 null
         */
        @SuppressWarnings("unchecked")
        private Map<String, Object> account(String username) {
            Object v = accounts().get(username);
            // 先用 instanceof 确认确实是 Map，再做强制转换，避免 ClassCastException；
            // 三元运算符：条件成立返回转换结果，否则返回 null
            return v instanceof Map ? (Map<String, Object>) v : null;
        }

        /**
         * 把内存数据写回磁盘。
         * <p>
         * 方法名带 Locked 是在提醒调用者：进入本方法前必须已经持有 lock。
         * <p>
         * 写入策略：先把完整内容写到同目录的 xxx.tmp，写成功后再移动到正式文件名。
         * 这样即使写入中途失败或断电，原来的 accounts.json 仍然完整可用。
         * 移动时优先使用操作系统的原子重命名（ATOMIC_MOVE），不支持时退回普通覆盖。
         */
        private void saveLocked() {
            // resolveSibling 在“同一个目录”下构造另一个文件名；
            // getFileName() 返回 Path，与字符串相加会自动调用 toString，得到 accounts.json.tmp
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            try {
                // 每次写入前确保父目录存在（运行期间目录可能被外部删除）
                Files.createDirectories(path.getParent());
                // Json.stringify 把 Map 序列化成 JSON 文本，再以 UTF-8 写入临时文件
                Files.writeString(tmp, Json.stringify(data), StandardCharsets.UTF_8);
                try {
                    // Files.move 的最后一个参数是可变参数（varargs），可以传任意多个选项：
                    // REPLACE_EXISTING 允许覆盖已存在的目标文件，
                    // ATOMIC_MOVE 要求整个移动操作不可分割，要么全部成功要么完全不发生
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    // 某些文件系统（例如部分网络盘、U 盘）不支持原子移动，
                    // 这里退化为普通覆盖移动，虽然原子性弱一些，但仍能完成保存
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ignored) {
                // 磁盘只读/空间不足时静默失败，登录仍可在内存中工作
            }
        }

        /**
         * 判断用户名是否已经存在。
         *
         * @param username 用户名
         * @return 存在返回 true
         */
        public boolean hasUser(String username) {
            // synchronized (lock) 是同步代码块：同一时刻只允许一个线程进入，
            // 其他线程会在块外等待，从而保护 data 不被并发修改
            synchronized (lock) {
                return accounts().containsKey(username);
            }
        }

        /**
         * 判断是否已经存在角色为 admin 的账户。
         * <p>
         * 启动时用它决定要不要生成初始管理员密码。
         *
         * @return 存在管理员返回 true
         */
        public boolean hasAdmin() {
            synchronized (lock) {
                // keySet() 返回所有用户名的集合；增强 for 逐个检查角色，
                // 直到找到管理员（提前 return）或遍历完所有用户名
                for (String name : accounts().keySet()) {
                    Map<String, Object> acct = account(name);
                    // 先判空排除脏数据，再比较角色字符串；这里用 String.valueOf 包了一层，
                    // 即使字段缺失也只会得到 "null"，不会空指针（常量写在 equals 左边是防御式风格）
                    if (acct != null && "admin".equals(String.valueOf(acct.get("role")))) {
                        return true;
                    }
                }
                // 全部遍历完仍未找到
                return false;
            }
        }

        /**
         * 返回可以安全暴露给前端/控制台的公开账户信息（绝不包含哈希值）。
         *
         * @param username 用户名
         * @return 含 username、role、must_change_password、created 的 Map；用户不存在返回 null
         */
        public Map<String, Object> getUser(String username) {
            synchronized (lock) {
                Map<String, Object> acct = account(username);
                if (acct == null) {
                    // 用户不存在
                    return null;
                }
                // 新建一个 Map，只挑公开字段放进去，而不是直接返回内部 Map。
                // 这样调用方即使修改返回结果，也动不到真实的账户数据（也看不到 hash）
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("username", username);
                // getOrDefault 是 Map 的默认方法（接口里带方法体的方法）：键存在就用它的值，
                // 不存在就用默认值 "user"；String.valueOf 再保证结果一定是字符串
                out.put("role", String.valueOf(acct.getOrDefault("role", "user")));
                // Json.getBoolean 会做类型兼容处理，第三个参数是“字段缺失时的默认值”
                out.put("must_change_password",
                        Json.getBoolean(acct, "must_change_password", false));
                // created 是“秒 + 小数”的 double；缺失时默认 0
                out.put("created", Json.getDouble(acct, "created", 0));
                return out;
            }
        }

        /**
         * 校验用户名与密码。
         * <p>
         * 关键设计：只在锁内读取哈希字符串，把耗时的 PBKDF2 计算放到锁外。
         * 否则一次登录会占住锁几十毫秒，其他登录/注册线程只能排队。
         *
         * @param username 用户名
         * @param password 明文密码
         * @return 校验成功返回公开账户信息，失败返回 null
         */
        public Map<String, Object> authenticate(String username, String password) {
            String hash;
            synchronized (lock) {
                // 第 1 段加锁：只做一次快速查找并复制出哈希字符串
                Map<String, Object> acct = account(username);
                if (acct == null) {
                    // 用户不存在，直接失败
                    return null;
                }
                hash = String.valueOf(acct.get("hash"));
            }
            // 第 2 段（锁外）：做昂贵的哈希校验，多个请求可以并行执行
            if (!PasswordUtil.verifyPassword(password, hash)) {
                // 密码不匹配，返回 null 表示认证失败
                return null;
            }
            // 密码匹配：进入第 3 段，重新加锁读取公开信息，避免返回已被删除的账户
            return getUser(username);
        }

        /**
         * 新增一个账户。
         *
         * @param username           用户名，不能为 null 或全空白
         * @param password           明文密码，不能为 null
         * @param role               角色，"admin" 或 "user"；传 null 时按 "user" 处理
         * @param mustChangePassword 是否要求该用户下次登录后立即修改密码
         * @return 添加成功返回 true；参数非法或用户名已存在返回 false
         */
        public boolean addUser(String username, String password, String role,
                               boolean mustChangePassword) {
            // isBlank()（Java 11+）判断字符串是否为 null 之外的空串或只含空格、制表符等
            if (username == null || username.isBlank() || password == null) {
                // 参数非法，直接拒绝
                return false;
            }
            // 参数合法才继续申请锁并检查重名
            synchronized (lock) {
                if (accounts().containsKey(username)) {
                    // 已存在同名用户，拒绝重复添加
                    return false;
                }
                // 不存在重名，继续组装账户对象
                Map<String, Object> acct = new LinkedHashMap<>();
                // 只保存哈希，绝不保存明文密码。注意这里在持锁期间做哈希计算，
                // 会让其他账户操作短暂等待，但能保证“检查重名 + 写入”是一个整体
                acct.put("hash", PasswordUtil.hashPassword(password));
                // 三元运算符：role 为 null 时使用默认角色 "user"
                acct.put("role", role == null ? "user" : role);
                acct.put("must_change_password", mustChangePassword);
                // 创建时间用“秒 + 小数”的 double 表示，与 Python 的 time.time() 习惯一致。
                // currentTimeMillis 是毫秒，除以 1000.0（浮点数）得到带小数的秒
                acct.put("created", (double) (System.currentTimeMillis() / 1000.0));
                accounts().put(username, acct);
                // 立即写盘，保证进程崩溃后新账户不丢失
                saveLocked();
                return true;
            }
        }

        /** 创建或重置 admin 密码（重置后强制下次登录修改）。 */
        public void setAdminPassword(String password) {
            synchronized (lock) {
                // 先取旧账户，用于判断是首次创建还是重置
                Map<String, Object> old = account("admin");
                Map<String, Object> acct = new LinkedHashMap<>();
                // 无论新建还是重置，都重新生成盐和哈希
                acct.put("hash", PasswordUtil.hashPassword(password));
                acct.put("role", "admin");
                // 标记为“下次登录必须改密”，与上面的方法注释相呼应
                acct.put("must_change_password", true);
                // 嵌套三元运算符：old 为 null（首次创建）就用当前时间；
                // 否则从旧账户里读 created，读不到再退回当前时间，从而保留原始创建时间
                acct.put("created", old == null
                        ? (double) (System.currentTimeMillis() / 1000.0)
                        : Json.getDouble(old, "created", System.currentTimeMillis() / 1000.0));
                // 覆盖式写入：若 admin 已存在则替换整个账户 Map
                accounts().put("admin", acct);
                saveLocked();
            }
        }

        /**
         * 修改密码。
         * <p>
         * 采用“两段加锁”：先在锁内取出旧哈希，锁外做耗时校验，再在锁内重新取账户并更新。
         * 第二段重新检查账户是否存在，是因为校验期间账户可能被其他线程删除。
         *
         * @param username    用户名
         * @param oldPassword 原密码
         * @param newPassword 新密码（长度等规则由调用方校验）
         * @return 成功返回 null；失败返回中文错误信息（项目内的约定）
         */
        public String changePassword(String username, String oldPassword, String newPassword) {
            String hash;
            synchronized (lock) {
                Map<String, Object> acct = account(username);
                if (acct == null) {
                    // 账户不存在：直接返回错误，不再做密码校验
                    return "账户不存在";
                }
                // 账户存在：复制出哈希，准备到锁外做耗时校验
                hash = String.valueOf(acct.get("hash"));
            }
            // 锁外校验旧密码
            if (!PasswordUtil.verifyPassword(oldPassword, hash)) {
                // 旧密码不正确：返回错误，不修改任何数据
                return "原密码错误";
            }
            // 旧密码正确：重新加锁，写入新哈希
            synchronized (lock) {
                // 重新取一次，防止刚才校验期间账户被删除
                Map<String, Object> acct = account(username);
                if (acct == null) {
                    // 账户已被删除：放弃本次修改
                    return "账户不存在";
                }
                acct.put("hash", PasswordUtil.hashPassword(newPassword));
                // 用户已经自己改过密码，清除“强制改密”标记
                acct.put("must_change_password", false);
                saveLocked();
            }
            // null 表示成功
            return null;
        }
    }

    // ==================================================================
    // 3. 会话管理
    // ==================================================================

    /**
     * 一个登录会话的只读快照。
     * <p>
     * 所有字段都声明为 final，对象一旦创建就不能修改，因此可以被多个线程安全地共享读取。
     * 这是一种最简单的“不可变对象（immutable object）”写法，不需要额外加锁。
     * <p>
     * 构造器没有 public 修饰符（包级私有），只允许同包（这里是默认包）的代码创建会话，
     * 其他包的代码无法直接 new Session，也就无法伪造一个任意用户名的会话对象。
     */
    public static final class Session {
        /** 用户名。游客会话可能是固定的访客名。 */
        public final String username;

        /** 角色："admin" 或 "user"，服务器据此判断权限。 */
        public final String role;

        /** 登录来源 IP，用于按 IP 批量吊销会话或审计。 */
        public final String ip;

        /** 是否为访客（未注册用户）会话。 */
        public final boolean guest;

        /** 过期时刻，单位毫秒，与 System.currentTimeMillis() 使用同一条时间轴。 */
        public final long expiresAt;

        /**
         * 构造会话快照。包级私有，外部应通过 SessionManager.create 获取会话。
         *
         * @param username  用户名
         * @param role      角色
         * @param ip        来源 IP
         * @param guest     是否访客
         * @param expiresAt 过期时刻（毫秒时间戳）
         */
        Session(String username, String role, String ip, boolean guest, long expiresAt) {
            // 逐个赋值，把构造参数保存到对象字段中；this 指“当前对象”
            this.username = username;
            this.role = role;
            this.ip = ip;
            this.guest = guest;
            this.expiresAt = expiresAt;
        }
    }

    /**
     * 服务端内存会话表：令牌到 Session 的映射。
     * <p>
     * 为什么放内存：令牌只在本次进程运行期间有效，服务重启后全部失效，简单且安全；
     * 也避免了把会话写入磁盘带来的持久化与清理问题。
     * <p>
     * 线程安全说明：
     * <ul>
     *   <li>sessions 的类型是 ConcurrentHashMap，即使多个 HTTP 工作线程同时读写，
     *       也不需要自己写 synchronized；它的迭代器是“弱一致”的，遍历时修改不会抛
     *       ConcurrentModificationException。</li>
     *   <li>created 是 AtomicLong，自增操作是原子的，多个线程同时加也不会丢计数。</li>
     *   <li>令牌是 256 位随机值，重复概率可以忽略，因此 put 不需要检查是否已存在。</li>
     * </ul>
     */
    public static final class SessionManager {
        /** 令牌到会话的映射。键是 Base64 字符串令牌，值是 Session 对象。 */
        private final Map<String, Session> sessions = new ConcurrentHashMap<>();

        /** 累计创建过的会话数，每次 create 成功即加一（只增不减，可用于运行统计）。 */
        private final AtomicLong created = new AtomicLong();

        /**
         * 创建会话并返回令牌。
         *
         * @param username 用户名
         * @param role     角色
         * @param ip       来源 IP
         * @param guest    是否访客
         * @return 客户端后续应携带的令牌字符串
         */
        public String create(String username, String role, String ip, boolean guest) {
            // 第 1 步：生成 32 字节（256 位）随机令牌，再做 URL 安全 Base64 编码
            String token = PasswordUtil.randomToken(32);
            long now = System.currentTimeMillis();
            // 第 2 步：简单的容量保护。会话超过 256 个时先清一遍过期的，
            // 避免长期运行后内存里堆积大量已失效会话。注意这是“粗略阈值”，不是硬上限；
            // 未超过则跳过清理，直接放入新会话
            if (sessions.size() > 256) {
                cleanExpired(now);
            }
            // 第 3 步：把新会话放入表中，过期时间 = 当前时间 + 有效期（12 小时）
            sessions.put(token, new Session(username, role, ip, guest,
                    now + SESSION_TTL_MS));
            // 第 4 步：原子自增计数
            created.incrementAndGet();
            return token;
        }

        /**
         * 校验令牌并返回对应会话。
         * <p>
         * 采用“惰性删除”：不在后台定时扫描，而是等令牌被访问时才发现并删除过期项。
         * 这样实现简单，也避免了额外的定时线程。
         *
         * @param token 客户端提交的令牌
         * @return 有效会话；令牌为空、不存在或已过期时返回 null
         */
        public Session validate(String token) {
            // 空令牌直接失败，省去后面一次哈希查找；非空才继续查表
            if (token == null || token.isEmpty()) {
                return null;
            }
            // ConcurrentHashMap.get 是线程安全的哈希查找，平均时间复杂度 O(1)
            Session s = sessions.get(token);
            if (s == null) {
                // 令牌不存在（可能是伪造，或服务重启前签发的已随进程消失）
                return null;
            }
            // 找到会话后再检查是否过期：过期时间早于当前时刻即视为失效
            if (s.expiresAt < System.currentTimeMillis()) {
                // 已过期：顺手删除，减少内存占用；即使并发下删了两次也无害
                sessions.remove(token);
                return null;
            }
            // 未过期：返回会话，调用方据此获得用户名与角色
            return s;
        }

        /**
         * 吊销单个令牌，相当于“退出登录”。
         *
         * @param token 要吊销的令牌；为 null 时忽略（避免空指针）
         */
        public void revoke(String token) {
            // token 为 null 时直接忽略；非 null 才执行删除
            if (token != null) {
                // 从 ConcurrentHashMap 中删除；键不存在时什么也不做，不会报错
                sessions.remove(token);
            }
        }

        /**
         * 吊销某个 IP 的全部会话（例如该 IP 触发安全策略时强制下线）。
         *
         * @param ip 来源 IP
         * @return 实际吊销的会话数量
         */
        public int revokeByIp(String ip) {
            int count = 0;
            // entrySet() 返回所有“键值对”的集合；增强 for 逐个遍历，直到全部检查完。
            // 边遍历边 remove 在这里是安全的，因为 ConcurrentHashMap 的迭代器是弱一致的
            for (Map.Entry<String, Session> e : sessions.entrySet()) {
                // e.getValue() 是 Session，e.getKey() 是对应的令牌
                if (e.getValue().ip.equals(ip)) {
                    // 匹配：remove 需要的是“键”（令牌），不是 Session 对象本身
                    sessions.remove(e.getKey());
                    count++;
                }
                // 不匹配则跳过，继续检查下一个会话
            }
            return count;
        }

        /**
         * 吊销某个用户的全部会话（例如管理员禁用该账号、或用户修改密码后强制重新登录）。
         *
         * @param username 用户名
         * @return 实际吊销的会话数量
         */
        public int revokeByUsername(String username) {
            int count = 0;
            // 同样是遍历所有键值对（直到取完），按 Session 里保存的用户名过滤
            for (Map.Entry<String, Session> e : sessions.entrySet()) {
                if (e.getValue().username.equals(username)) {
                    // 匹配：删除该会话并计数
                    sessions.remove(e.getKey());
                    count++;
                }
                // 不匹配则跳过，继续检查下一个会话
            }
            return count;
        }

        /**
         * 当前有效会话数量。
         *
         * @return 清理过期项之后的会话数
         */
        public int activeCount() {
            // 先清掉过期的，保证返回值反映“真实在线”
            cleanExpired(System.currentTimeMillis());
            return sessions.size();
        }

        /**
         * 导出当前所有有效会话的列表，供控制台/接口展示。
         *
         * @return 新的 List 副本，修改它不会影响内部会话表
         */
        public List<Session> snapshot() {
            cleanExpired(System.currentTimeMillis());
            // ArrayList 的构造器可以接收任意 Collection，这里把 values() 复制一份，
            // 避免把内部集合直接暴露给调用方
            return new ArrayList<>(sessions.values());
        }

        /**
         * 删除所有已过期的会话。
         *
         * @param now 当前时刻（毫秒）。由调用方传入，使同一轮清理使用同一个时间基准
         */
        private void cleanExpired(long now) {
            // 遍历所有键值对直到取完，发现过期就按令牌删除
            for (Map.Entry<String, Session> e : sessions.entrySet()) {
                if (e.getValue().expiresAt < now) {
                    // 已过期：删除
                    sessions.remove(e.getKey());
                }
                // 未过期：保留不动
            }
        }
    }

    // ==================================================================
    // 4. 登录失败限流
    // ==================================================================

    /**
     * 登录失败限流器：按 IP 记录失败时刻，用“滑动窗口”判断是否应暂时拒绝登录。
     * <p>
     * 算法：每个 IP 对应一个列表，里面保存每次失败的时间戳（毫秒）。
     * 判断能否登录时，先把窗口之外的旧记录删掉，再看剩下的条数是否小于上限。
     * 例如窗口 5 分钟、上限 5 次：最近 5 分钟内失败满 5 次，就返回不允许。
     * <p>
     * 线程安全：fails 是 ConcurrentHashMap，可以并发访问；每个 List 又用
     * {@code synchronized (list)} 单独保护，因为 ArrayList 不是线程安全的。
     * 锁的粒度是“单个 IP 的列表”，不同 IP 之间不会互相阻塞。
     */
    public static final class LoginLimiter {
        /** 窗口内允许的最大失败次数。 */
        private final int maxFails;

        /** 统计窗口长度，单位毫秒。 */
        private final long windowMs;

        /** IP 到“最近失败时间戳列表”的映射。列表元素是 Long（毫秒时间戳）。 */
        private final Map<String, List<Long>> fails = new ConcurrentHashMap<>();

        /**
         * 使用全局默认参数（5 次 / 5 分钟）构造。
         */
        public LoginLimiter() {
            // this(...) 调用同类中的另一个构造器，避免重复赋值代码
            this(LOGIN_MAX_FAILS, LOGIN_WINDOW_MS);
        }

        /**
         * 使用自定义参数构造，便于测试时缩短窗口。
         *
         * @param maxFails 窗口内最大失败次数
         * @param windowMs 窗口长度（毫秒）
         */
        public LoginLimiter(int maxFails, long windowMs) {
            this.maxFails = maxFails;
            this.windowMs = windowMs;
        }

        /**
         * 判断该 IP 现在是否还允许尝试登录。
         *
         * @param ip 来源 IP
         * @return 允许返回 true；最近窗口内失败次数已达上限则返回 false
         */
        public boolean allow(String ip) {
            long now = System.currentTimeMillis();
            // computeIfAbsent 是 Map 的默认方法：键存在就返回已有的值，
            // 不存在就用第二个参数（一个 lambda）算出一个新值放进去再返回。
            // 这里的 lambda 写成 k -> new ArrayList<>()，k 是键（ip，未使用），
            // 尖括号留空由编译器根据 Map 的泛型自动推断为 List<Long>
            List<Long> list = fails.computeIfAbsent(ip, k -> new ArrayList<>());
            synchronized (list) {
                // removeIf 是 Collection 的默认方法，接收一个 Predicate（返回 boolean 的 lambda），
                // 删除满足条件的元素。
                // 条件 now - t >= windowMs 表示“这条失败记录已经超出时间窗口”。
                // t 是 Long，参与减法时自动拆箱成 long
                list.removeIf(t -> now - t >= windowMs);
                // 剩余失败记录数还没达到上限，才允许继续尝试
                return list.size() < maxFails;
            }
        }

        /**
         * 记录一次登录失败。调用时机通常是密码校验失败之后。
         *
         * @param ip 来源 IP
         */
        public void recordFail(String ip) {
            long now = System.currentTimeMillis();
            // 同样先取出（或创建）该 IP 的列表
            List<Long> list = fails.computeIfAbsent(ip, k -> new ArrayList<>());
            synchronized (list) {
                // long 会自动装箱成 Long 再放进 List
                list.add(now);
            }
        }

        /**
         * 清除某个 IP 的失败记录，通常在登录成功后调用。
         *
         * @param ip 来源 IP
         */
        public void clear(String ip) {
            // 直接移除整个键，比清空列表更省内存
            fails.remove(ip);
        }
    }

    // ==================================================================
    // 5. 聚合服务
    // ==================================================================

    /**
     * 认证门面（Facade）：把账户存储、会话管理和登录限流组合成一个对象，
     * 供 Server 在启动时创建一次、之后反复使用。
     * <p>
     * 这样 Server 只需要持有 AuthService，就能完成“查账户、验密码、发令牌、限流”
     * 的全过程，不必自己管理三个独立对象。
     * <p>
     * 线程安全：三个内部组件各自负责自己的并发控制，AuthService 本身没有额外的
     * 可变字段，因此不需要再加锁。
     */
    public static final class AuthService {
        /** 账户存储，负责账号、密码哈希与角色。构造时创建，之后只读引用。 */
        public final AccountStore accounts;

        /** 会话表，负责令牌的创建与校验。字段初始化时直接 new，构造器无需再赋值。 */
        public final SessionManager sessions = new SessionManager();

        /** 登录失败限流器，使用默认的“5 次 / 5 分钟”参数。 */
        public final LoginLimiter limiter = new LoginLimiter();

        /**
         * 在指定数据目录下创建认证服务。
         *
         * @param dataDir 数据目录，例如项目下的 data 目录
         */
        public AuthService(Path dataDir) {
            // Path.resolve 把目录和文件名拼成完整路径，相当于 dataDir/accounts.json；
            // 使用 Path 而不是字符串拼接，可以自动处理不同操作系统的分隔符
            this.accounts = new AccountStore(dataDir.resolve("accounts.json"));
        }

        /**
         * 初始化 admin 账户。
         * @param reset true 表示每次启动都随机生成新密码；false 表示保留已有密码
         * @return 新生成的初始密码；若沿用旧密码则返回 null
         */
        public String ensureAdmin(boolean reset) {
            // 不要求重置、并且已经存在管理员：什么都不做。
            // 返回 null 表示“没有新密码需要展示给用户”
            if (!reset && accounts.hasAdmin()) {
                return null;
            }
            // 其余情况都生成 10 位随机密码，并写入（或覆盖）admin 账户
            String password = PasswordUtil.generatePassword(INITIAL_ADMIN_PASSWORD_LEN);
            accounts.setAdminPassword(password);
            // 返回明文密码，调用方负责打印到控制台，管理员才能第一次登录
            return password;
        }

        /** 控制台“重置 admin 密码”使用。 */
        public String resetAdminPassword() {
            // 与 ensureAdmin 的“重置”分支相同：生成随机密码、写入、返回明文
            String password = PasswordUtil.generatePassword(INITIAL_ADMIN_PASSWORD_LEN);
            accounts.setAdminPassword(password);
            return password;
        }
    }

    // ==================================================================
    // 6. 服务时长统计（对应 Python 的 UsageTracker）
    // ==================================================================

    /**
     * 服务运行时长统计器。
     * <p>
     * 统计口径：历史累计秒数（usage.json 里的 total_seconds）加上本次启动以来的秒数。
     * 后台线程每隔一段时间把累计值写盘，进程正常关闭时 close() 再保存一次。
     * <p>
     * 为什么需要“结算”这个概念：本次启动后的时间一直在增长，如果每次保存都把
     * “当前累计”重新加一遍就会重复计算。因此用一个 accountedStartMs 记录上次结算到
     * 哪个时刻，只有它之后的部分才是“尚未入账”的增量。
     * <p>
     * 线程安全：totalSeconds 与 accountedStartMs 只在 {@code synchronized (lock)} 内读写；
     * stopped 用 volatile 修饰，保证后台线程能及时看到主线程写入的停止标志。
     */
    public static final class UsageTracker {
        /** 时长文件路径，例如 data/usage.json。 */
        private final Path path;

        /** 保护 totalSeconds 与 accountedStartMs 的锁对象。 */
        private final Object lock = new Object();

        /** 本次进程启动的时刻（毫秒），构造时确定，之后不再变化。 */
        private final long bootTimeMs = System.currentTimeMillis();

        /** 上一次结算的时刻（毫秒）。它到当前时刻之间的时长还没有累加进 totalSeconds。 */
        private long accountedStartMs = bootTimeMs;

        /** 已结算的历史总秒数（包含以前进程保存的值，不含 accountedStartMs 之后的增量）。 */
        private double totalSeconds;

        /**
         * 停止标志。
         * <p>
         * volatile 是关键：它保证一个线程写入后，另一个线程立刻能看到最新值。
         * 若不加 volatile，后台线程可能一直读到缓存的 false，导致 while 循环无法退出。
         */
        private volatile boolean stopped;

        /** 后台自动保存线程。构造器末尾启动，close() 时中断。 */
        private final Thread autosave;

        /**
         * 使用默认的 30 秒自动保存间隔构造。
         *
         * @param path usage.json 的路径
         */
        public UsageTracker(Path path) {
            // 委托给下面带两个参数的构造器；30_000 毫秒 = 30 秒
            this(path, 30_000);
        }

        /**
         * 构造统计器并启动后台保存线程。
         *
         * @param path               usage.json 的路径
         * @param autosaveIntervalMs 自动保存间隔（毫秒），实际最小按 500 毫秒执行
         */
        public UsageTracker(Path path, long autosaveIntervalMs) {
            this.path = path;
            // 先从磁盘读取历史累计秒数；文件不存在或损坏时 load() 返回 0
            this.totalSeconds = load();
            try {
                // 提前创建父目录，避免第一次保存时因目录不存在而失败
                Files.createDirectories(path.getParent());
            } catch (IOException ignored) {
                // 写文件时再处理
            }
            // 创建后台线程。Thread 的构造器需要一个 Runnable（只有 run 方法的接口），
            // 这里用 lambda 写法：() -> { ... } 表示“无参数、方法体为花括号内容”。
            // 编译器会自动生成一个实现 Runnable 的匿名类实例
            this.autosave = new Thread(() -> {
                // 循环条件：stopped 仍为 false。close() 把它设为 true 后，下一轮检查就会退出
                while (!stopped) {
                    try {
                        // 让当前（后台）线程休眠指定毫秒；Math.max(500, ...) 防止间隔过小导致空转
                        Thread.sleep(Math.max(500, autosaveIntervalMs));
                    } catch (InterruptedException e) {
                        // 线程被 interrupt() 打断时 sleep 会抛此异常。
                        // 重新设置中断标记是推荐做法，让上层代码仍能知道“被中断过”
                        Thread.currentThread().interrupt();
                        // 直接结束 run 方法，线程随之终止
                        return;
                    }
                    // 醒来后保存一次；save() 内部会先结算再写盘
                    save();
                }
            // 第二个参数给线程起名，调试线程转储时便于辨认
            }, "usage-autosave");
            // 守护线程（daemon）：当所有非守护线程结束时，JVM 不会因为它还在运行而等待
            this.autosave.setDaemon(true);
            // start() 才会真正创建新线程并执行 run；直接调用 run() 只是普通方法调用
            this.autosave.start();
        }

        /**
         * 从磁盘读取历史累计秒数。
         *
         * @return 非负的累计秒数；文件不存在或内容损坏时返回 0
         */
        private double load() {
            try {
                if (Files.exists(path)) {
                    // 读文件 -> 解析 JSON -> 取出 total_seconds 字段
                    Map<String, Object> data = Json.parseObject(
                            Files.readString(path, StandardCharsets.UTF_8));
                    // Math.max(0, ...) 防止文件被手工改成负数
                    return Math.max(0, Json.getDouble(data, "total_seconds", 0));
                }
            } catch (Exception ignored) {
                // 损坏则从 0 开始
            }
            // 文件不存在或读取失败：从 0 开始累计
            return 0;
        }

        /** 本次服务上线累计秒数。 */
        public double sessionSeconds() {
            // 当前时刻减去启动时刻得到毫秒差，再除以 1000.0 得到带小数的秒；
            // Math.max(0, ...) 防止系统时钟被回拨导致出现负数
            return Math.max(0, (System.currentTimeMillis() - bootTimeMs) / 1000.0);
        }

        /** 已提供服务总秒数 = 历史累计 + 本次未入账部分。 */
        public double totalSeconds() {
            synchronized (lock) {
                // 只做读取和计算，不修改字段；加锁是为了让 totalSeconds 与
                // accountedStartMs 这一对值在同一时刻被读取，避免读到“半更新”状态
                return totalSeconds
                        + Math.max(0, (System.currentTimeMillis() - accountedStartMs) / 1000.0);
            }
        }

        /**
         * 结算并保存到磁盘：把“未入账的本次时长”并入 totalSeconds，再写文件。
         * <p>
         * 计算与字段更新在锁内完成，磁盘 IO 放在锁外，避免写文件时阻塞其他线程。
         */
        public void save() {
            double total;
            synchronized (lock) {
                // 第 1 步：计算新的累计值（历史 + 未入账部分）
                total = totalSeconds
                        + Math.max(0, (System.currentTimeMillis() - accountedStartMs) / 1000.0);
                // 第 2 步：把累计值写回字段，并把结算起点推进到当前时刻。
                // 这样下次再计算时，不会把这段时间重复加一次
                totalSeconds = total;
                accountedStartMs = System.currentTimeMillis();
            }
            // 第 3 步：锁外写盘。临时文件策略与 AccountStore 完全一致
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            try {
                Map<String, Object> data = new LinkedHashMap<>();
                data.put("total_seconds", total);
                // 记录更新时间：秒 + 小数
                data.put("updated", System.currentTimeMillis() / 1000.0);
                Files.createDirectories(path.getParent());
                Files.writeString(tmp, Json.stringify(data), StandardCharsets.UTF_8);
                try {
                    // 优先原子移动，保证读到的是完整文件而不是写了一半的内容
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    // 文件系统不支持原子移动时退回普通覆盖
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException ignored) {
                // 保存失败不影响服务
            }
        }

        /**
         * 停止后台线程并做最后一次保存。
         * <p>
         * 可以重复调用：第二次调用时 stopped 已经是 true，interrupt 也不会造成问题。
         */
        public void close() {
            // 先置停止标志（volatile 写），后台线程下一轮 while 判断就会退出
            stopped = true;
            // 再打断可能正在 sleep 的线程，让它不必等满一个保存间隔
            autosave.interrupt();
            // 主线程同步保存一次，确保停止前的时长不丢失
            save();
        }

        /**
         * 返回时长文件路径（供日志或界面显示）。
         *
         * @return usage.json 的 Path 对象
         */
        public Path path() {
            return path;
        }
    }

    /**
     * 把秒数格式化为 (HH:MM:SS, "共x年x月x日")。
     * 规则：计时串小时可超过 24；日历串仅在满 24 小时时返回。
     * <p>
     * 日历部分采用粗略换算：一年按 365 天、一个月按 30 天，不处理闰年和大小月，
     * 仅用于界面上“运行了多久”的展示，不用于精确日期计算。
     *
     * @param seconds 秒数，可为小数；负数按 0 处理
     * @return 长度为 2 的字符串数组：下标 0 是 HH:MM:SS，下标 1 是日历描述（不足一天时为空串）
     */
    public static String[] formatDuration(double seconds) {
        // 先转成整数秒。(long) 会直接截断小数部分，Math.max(0, ...) 保证负数不会被格式化成负时间
        long total = Math.max(0, (long) seconds);
        // 整数除法求小时数。注意这里不取模 24，所以运行超过一天时小时数会继续增长（如 26:00:00）
        long h = total / 3600;
        // 去掉整小时后剩下的秒数再除以 60，得到分钟；% 是取余运算符
        long m = (total % 3600) / 60;
        // 去掉整分钟后剩下的就是秒
        long s = total % 60;
        // String.format 用格式化字符串拼接：%02d 表示十进制整数、至少两位、不足补 0
        String hms = String.format("%02d:%02d:%02d", h, m, s);
        // 86400 = 24 * 60 * 60，即一天的秒数
        long days = total / 86400;
        if (days < 1) {
            // 不足一天：不需要日历串。返回长度为 2 的数组，用空串占位，
            // 调用方可以固定用 result[0]、result[1] 取值，不必判断数组长度
            return new String[]{hms, ""};
        }
        // 满一天后开始计算日历部分：先算整年，再算整月，最后是剩余天数
        long years = days / 365;
        // 扣掉整年后剩下的天数
        long rem = days % 365;
        // 粗略地每个月按 30 天
        long months = rem / 30;
        // 扣掉整月后剩下的天数
        long day = rem % 30;
        StringBuilder cal = new StringBuilder("共");
        // 只有数量大于 0 的部分才拼进去，避免出现“0年0月3日”这样的冗余文字。
        // append 返回当前 StringBuilder，因此可以链式调用 .append(...).append(...)
        if (years > 0) {
            cal.append(years).append("年");
        }
        if (months > 0) {
            cal.append(months).append("月");
        }
        if (day > 0) {
            cal.append(day).append("日");
        }
        // 用“匿名数组”语法直接构造返回值：new String[]{元素1, 元素2}
        return new String[]{hms, cal.toString()};
    }

    /**
     * 探测当前 JDK 是否提供 SHA-256 算法，供测试在环境异常时快速失败。
     * <p>
     * 方法签名中的 {@code throws NoSuchAlgorithmException} 表示这是一个“受检异常”：
     * 调用者必须用 try/catch 捕获，或者在自己的方法签名上继续声明抛出，否则编译不通过。
     * 这里故意不捕获，把“环境是否支持”的判断权交给调用者。
     *
     * @throws NoSuchAlgorithmException 当前 JDK 不提供 SHA-256 时抛出
     */
    static void ensureCryptoAvailable() throws NoSuchAlgorithmException {
        // 只需要拿到实例，不实际使用；JDK 都支持 SHA-256，正常情况下不会抛异常
        MessageDigest.getInstance("SHA-256");
    }
}
