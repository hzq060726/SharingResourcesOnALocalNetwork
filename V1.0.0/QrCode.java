/*
 * 文件：QrCode.java
 * <p>
 * 作用：实现“扫码免密登录”的令牌管理与二维码图片生成。手机扫描管理控制台
 * 展示的二维码后，可以直接以 guest 身份进入文件浏览页。
 * <p>
 * 项目位置：本文件位于项目根目录，与以下文件协作：
 * <ul>
 *   <li>Auth.java：提供密码学安全的随机字节（PasswordUtil.randomBytes）</li>
 *   <li>Server.java：提供 /api/auth/qr-login 接口，调用 validate 校验令牌</li>
 *   <li>ConsoleFrame.java / Main.java：调用 render/savePng 在界面展示或导出二维码</li>
 *   <li>Config.java：提供 qrEnabled 开关，决定构造参数的取值</li>
 * </ul>
 * <p>
 * 主要方法概览：
 * <ul>
 *   <li>{@link #QrCode(boolean)}：创建对象并立即生成第一个令牌</li>
 *   <li>{@link #regenerate()}：刷新令牌，使旧二维码立即失效</li>
 *   <li>{@link #validate(String)}：用恒定时间算法校验扫码请求携带的令牌</li>
 *   <li>{@link #loginUrl(String)}：拼接手机要访问的登录地址</li>
 *   <li>{@link #render(String, int)}：调用 ZXing 把文本画成二维码图片</li>
 *   <li>{@link #savePng(BufferedImage, Path)}：把图片安全地写入 PNG 文件</li>
 * </ul>
 * <p>
 * 阅读提示：本文件用到了第三方库 ZXing、AWT 图像、Base64、MessageDigest 和
 * NIO 文件 API，这些内容超出 Java 基础语法，注释会逐条解释其作用。
 */
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * 二维码登录（Java 版新增）
 * ========================
 * 设计目标：手机扫描管理控制台里的二维码后，直接进入文件浏览页，
 * 不再需要输入用户名/密码；而通过浏览器手动打开网址时，仍然必须登录。
 *
 * 实现原理：
 *   1. 服务启动时生成一个 192 位随机令牌（token），二维码内容为
 *      http://<电脑IP>:<端口>/?qr=<token>
 *   2. 手机浏览器打开该地址后，前端把 token POST 到 /api/auth/qr-login
 *   3. 服务端用恒定时间比较校验 token，通过后直接签发 guest 会话
 *   4. 管理员在控制台点“刷新二维码”后，旧 token 立即失效
 *
 * 注意：二维码相当于一次性的“免密门票”，请只在可信局域网展示。
 * <p>
 * 类职责：持有“是否启用二维码登录”的开关和当前令牌，并提供生成二维码图片、
 * 保存图片的静态工具方法。令牌字段用 volatile 修饰，保证多线程下读取到的
 * 总是某一次完整写入的值。
 */
public final class QrCode {

    /**
     * 令牌的随机字节数。24 字节 = 192 位，经 Base64 编码后正好是 32 个字符
     * （24 能被 3 整除，所以不带填充符）。数值越大越难被暴力猜测。
     */
    private static final int TOKEN_BYTES = 24;

    /**
     * 是否启用扫码登录。构造时确定，之后不再改变，因此用 final。
     * 为 false 时 validate 一律返回 false。
     */
    private final boolean enabled;

    /**
     * 当前有效的二维码令牌（Base64 URL 安全编码后的字符串）。
     * volatile 表示：一个线程写入后，其他线程立刻能看到新值。它只保证可见性，
     * 不保证复合操作的原子性；这里的换令牌逻辑放在 synchronized 方法里。
     */
    private volatile String token;

    /**
     * 创建二维码登录组件。
     *
     * @param enabled 是否启用扫码登录；false 表示彻底关闭该功能
     */
    public QrCode(boolean enabled) {
        // 先保存开关，再生成第一个令牌；构造完成时二维码立刻可用。
        this.enabled = enabled;
        regenerate();
    }

    /**
     * 生成新令牌并返回；旧令牌立即失效。
     * <p>
     * 方法带 synchronized：同一时刻只允许一个线程换令牌，避免两个线程
     * 各自生成一半、把字段写成互相覆盖的中间结果。
     *
     * @return 新生成的 Base64 令牌字符串
     */
    public synchronized String regenerate() {
        // 向 Auth.PasswordUtil 借一个密码学安全的随机数生成器，取出 24 个随机字节。
        byte[] buf = Auth.PasswordUtil.randomBytes(TOKEN_BYTES);
        // Base64.getUrlEncoder() 用 - 和 _ 代替标准 Base64 的 + 和 /，
        // 这样令牌可以安全地放进 URL 查询参数；
        // withoutPadding() 去掉末尾的 =，让二维码内容更短。
        token = Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
        return token;
    }

    /**
     * 读取当前令牌。
     *
     * @return 当前令牌。volatile 保证读到的不是“半个字符串”，
     *         但读的瞬间之后可能被 regenerate 替换成新值
     */
    public String token() {
        return token;
    }

    /**
     * 查询扫码登录是否启用。
     *
     * @return true 表示允许扫码登录
     */
    public boolean enabled() {
        return enabled;
    }

    /**
     * 恒定时间校验，避免通过响应时间猜测 token。
     * <p>
     * 普通字符串比较在发现第一个不同字符时就会返回，攻击者可以反复测量
     * 响应耗时，逐位猜出正确值；MessageDigest.isEqual 会逐字节比较完全部
     * 内容，耗时与“第几位不同”基本无关，因此叫“恒定时间比较”。
     *
     * @param candidate 手机端提交的令牌，可能为 null
     * @return 令牌有效且功能已启用时返回 true，否则返回 false
     */
    public boolean validate(String candidate) {
        // 功能关闭、没有提交、或只提交空白字符时，直接判定失败，避免后面的空指针。
        if (!enabled || candidate == null || candidate.isBlank()) {
            return false;
        }
        // 把两个字符串都按 UTF-8 转成字节数组。令牌本身是 ASCII 字符，
        // 显式指定 UTF-8 可以避免不同平台默认编码不同带来的差异。
        byte[] a = candidate.getBytes(StandardCharsets.UTF_8);
        byte[] b = token.getBytes(StandardCharsets.UTF_8);
        // 先比较长度：长度不同必然不相等，可以省去一次逐字节比较；
        // 长度相同才调用 isEqual 做恒定时间比较。&& 具有短路特性。
        return a.length == b.length && MessageDigest.isEqual(a, b);
    }

    /**
     * 拼接扫码地址。
     *
     * @param baseUrl 服务根地址，例如 http://192.168.0.100:8080
     * @return 形如 http://host:port/?qr=令牌 的完整地址
     */
    public String loginUrl(String baseUrl) {
        // 三元运算符：末尾已经有 / 就原样使用，否则补一个 /，保证拼接结果正确。
        String base = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        return base + "?qr=" + token;
    }

    /**
     * 生成二维码图片；ZXing 不可用时返回 null，由界面显示文字兜底。
     *
     * @param text 要编码的内容（这里通常是 loginUrl 的结果）
     * @param size 期望的图片边长（像素），内部保证不小于 64
     * @return 24 位 RGB 的二维码图片；任何失败都返回 null
     */
    public static BufferedImage render(String text, int size) {
        try {
            // QRCodeWriter 是 ZXing 提供的编码器，负责把字符串变成黑白点阵。
            QRCodeWriter writer = new QRCodeWriter();
            // EnumMap 的键必须是同一个枚举类型，内部用数组存放，比 HashMap 更省内存；
            // 泛型 <EncodeHintType, Object> 表示“键是编码提示枚举，值是任意对象”。
            Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
            // 提示 1：二维码内的文本按 UTF-8 编码，保证中文地址不乱码。
            hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
            // 提示 2：四周留 1 个模块宽的白边；太大浪费空间，太小影响识别。
            hints.put(EncodeHintType.MARGIN, 1);
            // 提示 3：纠错级别 M，约 15% 面积受损仍可识别，在清晰度与容量间折中。
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            // encode 执行真正的编码，参数依次为：内容、条码格式（QR_CODE）、
            // 宽、高、提示集合。Math.max(64, size) 防止调用者传入过小或负数，
            // 因为 ZXing 对非法尺寸会抛异常。
            BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE,
                    Math.max(64, size), Math.max(64, size), hints);
            // 创建与点阵同尺寸的内存图片。TYPE_INT_RGB 表示每个像素用一个 int
            // 保存（A、R、G、B 各 8 位），二维码不需要透明度。
            BufferedImage image = new BufferedImage(matrix.getWidth(), matrix.getHeight(),
                    BufferedImage.TYPE_INT_RGB);
            // 0xFF000000：不透明黑色（alpha=FF，R=G=B=00）。
            int black = 0xFF000000;
            // 0xFFFFFFFF：不透明白色。
            int white = 0xFFFFFFFF;
            // 外层循环遍历每一行（y 从上到下），内层循环遍历该行的每一列（x 从左到右）。
            // getHeight()/getWidth() 是点阵的模块数，循环边界就是图片尺寸。
            for (int y = 0; y < matrix.getHeight(); y++) {
                // 内层循环处理当前行的每一列，x 从 0 到宽度减 1。
                for (int x = 0; x < matrix.getWidth(); x++) {
                    // matrix.get(x, y) 为 true 表示该位置是黑点；
                    // setRGB 把黑或白写入图片的对应像素。
                    image.setRGB(x, y, matrix.get(x, y) ? black : white);
                }
            }
            return image;
        } catch (WriterException | RuntimeException | LinkageError e) {
            // WriterException：内容过长等编码失败；
            // RuntimeException：参数非法等运行时问题；
            // LinkageError：classpath 缺少 ZXing 时类加载失败（Error 不是 Exception）。
            // 三者统一返回 null，让界面退化为显示文字链接，而不是让程序崩溃。
            return null;
        }
    }

    /**
     * 把二维码保存为 PNG 文件（先写临时文件再替换）。
     * <p>
     * 先写 .tmp 再原子替换，可以避免程序中途退出时留下半个损坏的 PNG，
     * 也能让正在读取旧文件的程序继续读到完整内容。
     *
     * @param image 要保存的图片，可为 null
     * @param path  目标文件路径，可为 null
     * @return 保存成功返回 true；参数为空或发生任何 I/O 异常返回 false
     */
    public static boolean savePng(BufferedImage image, Path path) {
        // 空值保护：没有图片或没有路径时无需尝试写文件。
        if (image == null || path == null) {
            return false;
        }
        try {
            // 取绝对路径的父目录；如果 path 只有文件名，父目录仍会是一个有效路径。
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                // 目录不存在就逐级创建；已存在时不会报错。
                Files.createDirectories(parent);
            }
            // 在目标文件旁边构造临时文件名，例如 qr.png.tmp。
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            // ImageIO.write 返回 false 表示找不到能写 png 的编码器；
            // tmp.toFile() 把 NIO 的 Path 转成旧式 File，因为该 API 只接受 File。
            if (!ImageIO.write(image, "png", tmp.toFile())) {
                return false;
            }
            // REPLACE_EXISTING 表示目标已存在时覆盖；同一目录内移动通常是原子操作。
            Files.move(tmp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) {
            // 磁盘只读、权限不足、临时文件被占用等都可能抛异常；
            // 这里吞掉异常并返回 false，由调用方决定如何提示用户。
            return false;
        }
    }
}
