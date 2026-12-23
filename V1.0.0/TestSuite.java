/*
 * 文件：TestSuite.java
 * <p>
 * 作用：本项目的综合测试入口，对应 Python 版项目中的 test.py。它不依赖 JUnit
 * 等测试框架，而是用 check(name, condition) 手工统计通过/失败数量，最后用
 * System.exit 的退出码表示整体结果（0 全部通过，1 有失败）。
 * <p>
 * 项目位置：位于项目根目录，是最外层的集成测试。它直接调用：
 * <ul>
 *   <li>Json.java：JSON 序列化与解析</li>
 *   <li>Auth.java：密码哈希、账户、会话、限流、使用时长</li>
 *   <li>Devices.java：设备注册表</li>
 *   <li>QrCode.java：二维码令牌与图片</li>
 *   <li>Config.java / Server.java：启动真实 HTTP 服务并发起请求</li>
 *   <li>Monitor.java：资源采样</li>
 * </ul>
 * <p>
 * 测试分组与主要方法：
 * <ol>
 *   <li>{@link #testJson()}：对象、数组、转义、非法输入</li>
 *   <li>{@link #testAuth()}：哈希、账户、会话、限流、时长持久化</li>
 *   <li>{@link #testDevices()}：IP 归一化、UA 识别、状态与流量</li>
 *   <li>{@link #testQrCode()}：令牌刷新、二维码生成与解码、PNG 保存</li>
 *   <li>{@link #testServer()}：真实 HTTP 请求的端到端测试</li>
 * </ol>
 * <p>
 * 阅读提示：本文件涉及 HttpClient、lambda、方法引用、Stream、Optional、
 * try-with-resources、var、泛型集合、位运算和 NIO 等语法，注释会逐条说明。
 * 测试代码里的字符串常量是断言依据，不能随意改动。
 */
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * 综合测试脚本（对应 Python 项目的 test.py）
 * ==========================================
 * 覆盖：
 *   1. Json 工具
 *   2. 密码哈希、账户存储、会话、限流、服务时长
 *   3. 设备注册表（名称推断、状态切换、本机 MAC）
 *   4. 二维码生成与解码、令牌刷新
 *   5. HTTP 文件服务器：登录、扫码登录、目录、搜索、Range、缩略图、
 *      路径穿越防护、暂停/禁用设备、退出登录
 *
 * 运行方式：
 *   javac -encoding UTF-8 -cp "lib\*" -d build\classes *.java
 *   java -cp "build\classes;lib\*" TestSuite
 * <p>
 * 类职责：提供 main 入口、断言计数、临时目录管理，以及各分组的测试方法。
 * 所有方法都是 static，类不需要实例化；测试串行执行，因此计数器不必同步。
 */
public final class TestSuite {

    /** 已通过的断言数量，由 check 累加。 */
    private static int passed;
    /** 已失败的断言数量，由 check 累加。 */
    private static int failed;
    /** 本次测试使用的临时根目录，main 开始时创建，finally 中删除。 */
    private static Path tempBase;
    /** 项目根目录（由 Config.findProjectDir 找到），用于定位 web 静态资源。 */
    private static Path webRoot;

    /**
     * 测试程序入口。
     *
     * @param args 命令行参数；本程序不使用
     */
    public static void main(String[] args) {
        // 打印标题，方便在控制台输出中定位本次测试。
        System.out.println("==============================================");
        System.out.println("  局域网文件共享（Java 版）综合测试");
        System.out.println("==============================================");
        try {
            // 创建本次测试专用的临时目录，避免污染真实数据；前缀便于识别残留。
            tempBase = Files.createTempDirectory("lfs-java-test-");
            // 定位项目根目录，后续把 web 目录作为静态资源根。
            webRoot = Config.findProjectDir();

            // 按“底层工具 → 上层服务”的顺序执行测试分组。
            testJson();
            testAuth();
            testDevices();
            testQrCode();
            testServer();
        } catch (Throwable t) {
            // 捕获 Throwable 而不是 Exception：断言错误、类加载错误也能兜住。
            // 任何未预期异常都记为一次失败，并打印堆栈帮助定位。
            failed++;
            System.out.println("[失败] 测试执行异常：" + t);
            t.printStackTrace(System.out);
        } finally {
            // 无论成功失败都要清理临时文件，避免磁盘残留。
            cleanup();
        }

        System.out.println();
        System.out.println("==============================================");
        // printf 中 %d 是整数占位符，%n 是平台无关的换行符。
        System.out.printf("  结果：%d 通过 / %d 失败%n", passed, failed);
        System.out.println("==============================================");
        // 退出码 0 表示全部通过，1 表示有失败；脚本或 CI 可据此判断结果。
        System.exit(failed == 0 ? 0 : 1);
    }

    /**
     * 记录一条断言结果并打印。
     *
     * @param name      断言名称，会显示在控制台
     * @param condition 断言条件，true 表示通过
     */
    private static void check(String name, boolean condition) {
        if (condition) {
            // 条件成立：通过计数加一，输出“通过”。
            passed++;
            System.out.println("  [通过] " + name);
        } else {
            // 条件不成立：失败计数加一，输出“失败”，但继续执行后续断言。
            failed++;
            System.out.println("  [失败] " + name);
        }
    }

    /**
     * 打印一个测试分组的分隔标题。
     *
     * @param title 分组名称
     */
    private static void section(String title) {
        // 先输出空行，再输出带 --- 的标题，增强可读性。
        System.out.println();
        System.out.println("--- " + title + " ---");
    }

    // ------------------------------------------------------------------
    // 1. JSON
    // ------------------------------------------------------------------

    /**
     * 测试第 1 组：Json 工具。
     * <p>
     * 覆盖对象构造、序列化、解析、中文与引号转义、嵌套对象、数组、
     * 非法输入兜底以及数字类型。
     */
    private static void testJson() {
        section("1. Json 工具");
        // Json.obj 是可变参数方法：key1, value1, key2, value2 ... 成对传入。
        // 因为 Map.of 不允许 null 值，这里用 Json.obj 来支持 "empty", null。
        Map<String, Object> obj = Json.obj(
                "ok", true,
                "name", "中文 & 引号\"",
                "nested", Json.obj("a", 1, "b", List.of("x", "y")),
                "empty", null);
        // 序列化成 JSON 文本；Map<String, Object> 表示键是字符串、值可以是任意类型。
        String text = Json.stringify(obj);
        // 再解析回 Map，验证“序列化 → 解析”往返一致。
        Map<String, Object> parsed = Json.parseObject(text);
        // getBoolean(容器, 键, 默认值)：键不存在或类型不符时返回默认值。
        check("对象序列化/解析", Json.getBoolean(parsed, "ok", false));
        // 字符串里的 \" 是转义的双引号；比较解析后是否还原为原始中文和引号。
        check("中文与转义还原", "中文 & 引号\"".equals(Json.getString(parsed, "name", "")));
        // getObject 取出嵌套 Map，再从中读取 long 型的 a，-1 是默认值。
        check("嵌套对象", Json.getLong(Json.getObject(parsed, "nested"), "a", -1) == 1);
        // getList 返回 List<Object>，size() 为 2 表示数组元素个数正确。
        check("数组", Json.getList(Json.getObject(parsed, "nested"), "b").size() == 2);
        // 非法 JSON 不应抛异常，而应返回空 Map，因此 isEmpty() 为 true。
        check("非法 JSON 返回空对象", Json.parseObject("{broken").isEmpty());
        // 1.5 解析后应是 double 类型，用 getDouble 读取并比较。
        check("JSON 数字类型", Json.getDouble(Json.parseObject("{\"x\":1.5}"), "x", 0) == 1.5);
    }

    // ------------------------------------------------------------------
    // 2. 认证
    // ------------------------------------------------------------------

    /**
     * 测试第 2 组：认证、账户、会话、限流与服务时长。
     *
     * @throws Exception 账户文件读写、Thread.sleep 等可能抛出异常，交给 main 统一捕获
     */
    private static void testAuth() throws Exception {
        section("2. 认证 / 账户 / 会话 / 时长");
        // 用固定密码生成 PBKDF2 哈希；正常情况下哈希串带算法前缀和随机盐。
        String hash = Auth.PasswordUtil.hashPassword("Admin@123");
        check("哈希格式", hash.startsWith("pbkdf2_sha256$"));
        check("正确密码通过", Auth.PasswordUtil.verifyPassword("Admin@123", hash));
        check("错误密码拒绝", !Auth.PasswordUtil.verifyPassword("Wrong@123", hash));
        // 在哈希末尾追加 "ff" 模拟被篡改：校验必须失败。
        check("篡改哈希拒绝", !Auth.PasswordUtil.verifyPassword("Admin@123", hash + "ff"));
        // 每次哈希都使用新的随机盐，所以同一密码两次结果不可能相同。
        check("相同密码不同盐", !hash.equals(Auth.PasswordUtil.hashPassword("Admin@123")));

        String pwd = Auth.PasswordUtil.generatePassword(10);
        check("初始密码长度 10", pwd.length() == 10);
        // chars() 把字符串转成 IntStream（每个字符的 Unicode 码点）；
        // anyMatch 接收判断函数，只要有一个字符满足就返回 true。
        // Character::isUpperCase 是方法引用，等价于 c -> Character.isUpperCase(c)。
        check("初始密码含大写", pwd.chars().anyMatch(Character::isUpperCase));
        check("初始密码含小写", pwd.chars().anyMatch(Character::isLowerCase));
        check("初始密码含数字", pwd.chars().anyMatch(Character::isDigit));
        // 这里用 lambda：c 既不是字母也不是数字，即特殊字符。
        check("初始密码含特殊字符", pwd.chars().anyMatch(c -> !Character.isLetterOrDigit(c)));
        check("两次密码不同", !pwd.equals(Auth.PasswordUtil.generatePassword(10)));

        Path dataDir = tempBase.resolve("auth");
        // AccountStore 把账户保存到指定 JSON 文件；构造时可能读取已有文件。
        Auth.AccountStore store = new Auth.AccountStore(dataDir.resolve("accounts.json"));
        check("新增账户", store.addUser("admin", "Init#12345", "admin", true));
        check("重复用户名拒绝", !store.addUser("admin", "Other#123", "admin", false));
        // authenticate 成功返回用户信息，失败返回 null。
        check("正确密码登录", store.authenticate("admin", "Init#12345") != null);
        check("错误密码拒绝", store.authenticate("admin", "wrong") == null);
        // 返回给前端的公开信息不应包含 hash 字段，避免泄露密码哈希。
        check("公开信息不含哈希",
                store.getUser("admin") != null && !store.getUser("admin").containsKey("hash"));
        // 新建账户时传了 mustChange=true，读取时应为 true。
        check("强制改密标记", Json.getBoolean(store.getUser("admin"),
                "must_change_password", false));
        String error = store.changePassword("admin", "Init#12345", "NewPass#2026");
        // 约定：成功返回 null，失败返回错误信息字符串。
        check("修改密码成功", error == null);
        check("旧密码失效", store.authenticate("admin", "Init#12345") == null);
        check("新密码生效", store.authenticate("admin", "NewPass#2026") != null);
        check("改密后清除标记",
                !Json.getBoolean(store.getUser("admin"), "must_change_password", true));

        // SessionManager 在内存中维护 token 到会话信息的映射。
        Auth.SessionManager sessions = new Auth.SessionManager();
        String token = sessions.create("admin", "admin", "192.168.1.2", false);
        // validate 对有效 token 返回会话对象，对无效 token 返回 null。
        check("会话创建并验证", sessions.validate(token) != null);
        check("无效令牌拒绝", sessions.validate("fake-token") == null);
        // revokeByIp 返回被注销的会话数量，这里应为 1。
        check("按 IP 注销", sessions.revokeByIp("192.168.1.2") == 1);
        check("注销后失效", sessions.validate(token) == null);

        // LoginLimiter(最大失败次数=2, 时间窗口=10 秒)；10_000 是带下划线的字面量，等于 10000。
        Auth.LoginLimiter limiter = new Auth.LoginLimiter(2, 10_000);
        check("限流初始允许", limiter.allow("1.2.3.4"));
        limiter.recordFail("1.2.3.4");
        check("失败 1 次仍允许", limiter.allow("1.2.3.4"));
        limiter.recordFail("1.2.3.4");
        // 达到 2 次失败后，窗口内不再允许该 IP 尝试。
        check("失败 2 次后拒绝", !limiter.allow("1.2.3.4"));
        // 限流按 IP 隔离，另一个 IP 不受影响。
        check("其他 IP 不受影响", limiter.allow("5.6.7.8"));

        Path usagePath = dataDir.resolve("usage.json");
        // UsageTracker(保存路径, 自动保存间隔毫秒)。
        Auth.UsageTracker tracker = new Auth.UsageTracker(usagePath, 60_000);
        // 等待 200 毫秒，让“本次在线时长”明显大于 0。
        Thread.sleep(200);
        check("本次上线计时 > 0", tracker.sessionSeconds() > 0);
        tracker.save();
        double total1 = tracker.totalSeconds();
        // 重新构造一个 tracker 读取同一个文件，验证数据确实落盘。
        Auth.UsageTracker tracker2 = new Auth.UsageTracker(usagePath, 60_000);
        // 允许 0.5 秒误差：写入与读取之间可能还有时间流逝或精度差异。
        check("时长落盘后可重新加载", tracker2.totalSeconds() >= total1 - 0.5);
        tracker.close();
        tracker2.close();

        // formatDuration 返回长度为 2 的数组：[0] 是 HH:MM:SS，[1] 是日历描述。
        String[] d1 = Auth.formatDuration(90);
        check("90 秒 = 00:01:30", "00:01:30".equals(d1[0]));
        // 不足一天时，日历描述为空字符串。
        check("90 秒无日历串", d1[1].isEmpty());
        String[] d2 = Auth.formatDuration(90061);
        // 90061 秒超过一天，日历串应包含“日”。
        check("超 24h 显示日历", !d2[1].isEmpty() && d2[1].contains("日"));
        String[] d3 = Auth.formatDuration(370 * 86400 + 3600);
        check("1 年 5 日格式", "共1年5日".equals(d3[1]));
    }

    // ------------------------------------------------------------------
    // 3. 设备
    // ------------------------------------------------------------------

    /**
     * 测试第 3 组：设备注册表。
     * <p>
     * 覆盖 IP 归一化、User-Agent 识别、本机 MAC、设备状态、用户关联和流量统计。
     */
    private static void testDevices() {
        section("3. 设备注册表");
        // IPv6 回环地址 ::1 应统一成 IPv4 的 127.0.0.1，方便后续按 IP 作为键。
        check("IPv6 回环归一化", "127.0.0.1".equals(Devices.normalizeIp("::1")));
        // IPv4-mapped IPv6 地址应还原为点分十进制 IPv4。
        check("IPv4 映射归一化", "192.168.0.5".equals(
                Devices.normalizeIp("::ffff:192.168.0.5")));
        // 用一个典型的安卓 Chrome UA 字符串（分两段拼接）测试设备名推断。
        String ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 "
                + "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";
        check("Android/Chrome 识别", Devices.deviceLabel(ua).contains("Android")
                && Devices.deviceLabel(ua).contains("Chrome"));
        // try-with-resources：Devices 实现 AutoCloseable，代码块结束时自动 close()，
        // 即使中途抛异常也会关闭，避免后台线程或资源泄漏。
        try (Devices probe = new Devices()) {
            // 本机回环地址无法读取真实 MAC，约定显示为“本机”。
            check("本机 MAC", "本机".equals(probe.lookupMac("127.0.0.1")));
        }

        Devices devices = new Devices();
        try {
            // touch 表示“该 IP 发起了一次请求”：不存在就登记，存在则更新计数。
            Devices.Device d = devices.touch("127.0.0.1", ua);
            check("设备被记录", devices.get("127.0.0.1") != null);
            // requests 是 AtomicInteger；get() 读取当前请求次数，首次应为 1。
            check("请求计数", d.requests.get() == 1);
            check("本机设备名", d.displayName().contains("本机"));
            devices.setState("127.0.0.1", Devices.State.PAUSED);
            // 枚举比较可以直接用 ==，因为每个枚举常量在 JVM 中只有一份实例。
            check("暂停状态", devices.stateOf("127.0.0.1") == Devices.State.PAUSED);
            devices.setState("127.0.0.1", Devices.State.DISABLED);
            check("禁用状态", devices.stateOf("127.0.0.1") == Devices.State.DISABLED);
            devices.attachUser("127.0.0.1", "admin", "admin", false);
            check("设备关联用户", "admin".equals(devices.get("127.0.0.1").username));
            devices.recordBytes("127.0.0.1", 100, 200);
            // AtomicLong.get() 读取累计流量；入站 100、出站 200 应被精确记录。
            check("设备流量统计", devices.get("127.0.0.1").bytesIn.get() == 100
                    && devices.get("127.0.0.1").bytesOut.get() == 200);
        } finally {
            // 第二个 Devices 不是 try-with-resources，需要手动关闭。
            devices.close();
        }
    }

    // ------------------------------------------------------------------
    // 4. 二维码
    // ------------------------------------------------------------------

    /**
     * 测试第 4 组：二维码。
     * <p>
     * 覆盖令牌生成/校验/刷新、关闭开关、图片渲染、ZXing 解码回读和 PNG 保存。
     *
     * @throws Exception 保存文件等 I/O 操作可能抛出异常
     */
    private static void testQrCode() throws Exception {
        section("4. 二维码生成");
        QrCode qr = new QrCode(true);
        String token1 = qr.token();
        // 24 字节经 Base64 后是 32 个字符，这里要求至少 24 个字符。
        check("令牌非空", token1 != null && token1.length() >= 24);
        check("令牌校验通过", qr.validate(token1));
        check("错误令牌拒绝", !qr.validate("wrong-token"));
        String url = qr.loginUrl("http://192.168.0.100:8080");
        check("扫码地址包含 token", url.contains("?qr=" + token1));
        // 刷新后 token 字段变成新值，旧 token 必须失效。
        qr.regenerate();
        check("刷新后旧令牌失效", !qr.validate(token1));
        // enabled=false 时即使 token 正确也拒绝。
        check("关闭二维码后拒绝", !new QrCode(false).validate(token1));

        BufferedImage image = QrCode.render(url, 320);
        check("二维码图片生成", image != null && image.getWidth() >= 300);
        if (image != null) {
            // 只有图片生成成功才继续解码，避免对 null 调用方法。
            int w = image.getWidth();
            int h = image.getHeight();
            // 准备一个长度为“宽 × 高”的 int 数组，用来一次取出整张图的像素。
            int[] pixels = new int[w * h];
            // getRGB 的 7 个参数依次为：起点 x、y、宽、高、目标数组、数组偏移、每行跨度。
            // 这一步把 BufferedImage 转成 ZXing 能理解的原始像素数组。
            image.getRGB(0, 0, w, h, pixels, 0, w);
            // RGBLuminanceSource 把彩色像素转成亮度信息；二维码是黑白的，正好适用。
            RGBLuminanceSource source = new RGBLuminanceSource(w, h, pixels);
            // HybridBinarizer 把灰度图二值化为黑白点阵；MultiFormatReader.decode
            // 识别并返回 Result，getText() 就是解码出的原始字符串。
            Result decoded = new MultiFormatReader().decode(
                    new BinaryBitmap(new HybridBinarizer(source)));
            check("二维码可被解码且内容一致", url.equals(decoded.getText()));
            Path png = tempBase.resolve("qr-test.png");
            // 保存后还要用 Files.isRegularFile 确认磁盘上确实存在普通文件。
            check("二维码保存 PNG", QrCode.savePng(image, png) && Files.isRegularFile(png));
        }
    }

    // ------------------------------------------------------------------
    // 5. HTTP 服务器
    // ------------------------------------------------------------------

    /**
     * 测试第 5 组：HTTP 文件服务器（端到端）。
     * <p>
     * 先构造临时共享目录和真实文件，再启动监听随机端口的 Server，
     * 然后用 JDK 自带的 HttpClient 逐个请求接口并断言状态码/响应头/响应体。
     *
     * @throws Exception 文件写入、服务器启动、HTTP 请求等都可能抛出异常
     */
    private static void testServer() throws Exception {
        section("5. HTTP 文件服务器");
        // 共享根目录及两个中文子目录，用于验证中文路径的 URL 编码。
        Path root = tempBase.resolve("shared");
        Path docs = root.resolve("文档");
        Path photos = root.resolve("照片");
        // createDirectories 会连同不存在的父目录一起创建。
        Files.createDirectories(docs);
        Files.createDirectories(photos);
        // 写入文本和 CSV 测试文件；显式指定 UTF-8 保证中文内容正确。
        Files.writeString(docs.resolve("说明.txt"), "测试文档内容\n第二行", StandardCharsets.UTF_8);
        Files.writeString(docs.resolve("清单.csv"), "名称,数量\n苹果,3", StandardCharsets.UTF_8);
        // 构造一张 800×600 的 RGB 图片，作为缩略图测试素材。
        BufferedImage sample = new BufferedImage(800, 600, BufferedImage.TYPE_INT_RGB);
        // 双重循环遍历每个像素，生成横向（红）与纵向（绿）渐变，蓝色固定 120。
        for (int y = 0; y < 600; y++) {
            // 内层循环处理当前行的每一列，x 从 0 到 799。
            for (int x = 0; x < 800; x++) {
                // << 16 把红色移到高 8 位，<< 8 把绿色移到中间 8 位，再用 | 拼成 0xRRGGBB。
                sample.setRGB(x, y, (x * 255 / 800) << 16 | (y * 255 / 600) << 8 | 120);
            }
        }
        ImageIO.write(sample, "png", photos.resolve("样张.png").toFile());
        // 构造 2048 字节的二进制数据，供 Range 请求测试。
        byte[] rangeData = new byte[2048];
        // 遍历数组每个下标，填入 0~250 循环的字节值（i % 251）。
        for (int i = 0; i < rangeData.length; i++) {
            rangeData[i] = (byte) (i % 251);
        }
        Files.write(root.resolve("二进制.bin"), rangeData);

        Path dataDir = tempBase.resolve("server-data");
        Config cfg = new Config();
        // projectDir 用于定位模板等资源，webDir 是静态文件目录。
        cfg.projectDir = webRoot;
        cfg.webDir = webRoot.resolve("web");
        cfg.dataDir = dataDir;
        // roots 是共享目录列表，0 号根目录对应 URL 中的 /files/0/。
        cfg.roots.add(root);
        cfg.host = "127.0.0.1";
        // 端口 0 表示让操作系统分配一个空闲端口，避免测试时端口冲突。
        cfg.port = 0;
        // 每次启动都重置 admin 密码，测试才能拿到确定的新密码。
        cfg.resetAdminPassword = true;
        cfg.qrEnabled = true;

        // 第二个参数是日志回调；这里用空 lambda，表示测试时不打印服务日志。
        Server server = new Server(cfg, msg -> { });
        server.start();
        // start() 之后才能真正知道操作系统分配到的端口。
        int port = server.port();
        String base = "http://127.0.0.1:" + port;
        // HttpClient 是 JDK 11+ 自带的 HTTP 客户端，用建造者模式配置。
        HttpClient client = HttpClient.newBuilder()
                // 固定 HTTP/1.1，避免测试环境协商 h2c 带来差异。
                .version(HttpClient.Version.HTTP_1_1)
                // 连接超时 5 秒，防止测试卡死。
                .connectTimeout(java.time.Duration.ofSeconds(5))
                .build();
        try {
            // 每个 req 的参数依次为：客户端、方法、URL、JSON 请求体、令牌、额外请求头。
            Resp home = req(client, "GET", base + "/", null, null, null);
            check("首页无需登录可访问", home.status == 200
                    && home.text().contains("局域网文件共享"));
            Resp css = req(client, "GET", base + "/static/style.css", null, null, null);
            check("静态样式可访问", css.status == 200
                    && css.text().contains("--accent"));
            Resp noAuth = req(client, "GET", base + "/api/list", null, null, null);
            check("未登录访问 /api/list 返回 401", noAuth.status == 401);

            // 用错误密码登录，服务端应返回 401 Unauthorized。
            Resp badLogin = req(client, "POST", base + "/api/auth/login",
                    "{\"username\":\"admin\",\"password\":\"wrong\"}", null, null);
            check("错误密码登录返回 401", badLogin.status == 401);

            // 服务启动时若重置了密码，会生成一个 10 位的初始密码。
            String adminPwd = server.initialAdminPassword();
            check("启动时生成 admin 初始密码", adminPwd != null && adminPwd.length() == 10);
            // 用 Json.obj 构造请求体再序列化，避免手工拼接字符串时忘记转义。
            Resp login = req(client, "POST", base + "/api/auth/login",
                    Json.stringify(Json.obj("username", "admin", "password", adminPwd)),
                    null, null);
            check("正确登录返回 200", login.status == 200);
            // 解析登录响应：顶层 token 用于后续 Authorization 头，user 是用户信息。
            Map<String, Object> loginData = Json.parseObject(login.text());
            String adminToken = Json.getString(loginData, "token", "");
            check("登录返回 token", !adminToken.isEmpty());
            check("登录返回必须改密", Json.getBoolean(
                    Json.getObject(loginData, "user"), "must_change_password", false));

            // 带上 Bearer 令牌访问 /api/auth/me，验证会话有效。
            Resp me = req(client, "GET", base + "/api/auth/me", null, adminToken, null);
            check("me 返回 200", me.status == 200);

            // path 参数含中文，必须经 enc() 做 URL 编码，否则服务端可能解析失败。
            Resp list = req(client, "GET",
                    base + "/api/list?path=" + enc("文档"), null, adminToken, null);
            check("登录后目录列表 200", list.status == 200);
            check("目录列表包含说明.txt", list.text().contains("说明.txt"));

            Resp info = req(client, "GET", base + "/api/info", null, adminToken, null);
            check("服务器信息接口", info.status == 200 && info.text().contains("1.0.0"));

            Resp search = req(client, "GET",
                    base + "/api/search?q=" + enc("说明"), null, adminToken, null);
            check("文件名搜索", search.status == 200 && search.text().contains("说明.txt"));

            // URL 形式 /files/<根编号>/<子路径>，0 表示 cfg.roots 中的第一个共享目录。
            Resp text = req(client, "GET",
                    base + "/files/0/" + enc("文档") + "/" + enc("说明.txt"),
                    null, adminToken, null);
            check("文本文件下载", text.status == 200
                    && text.text().contains("测试文档内容"));

            // 构造 Range 请求头，只取前 63 个字节（0-62 是闭区间）。
            Map<String, String> rangeHeader = new LinkedHashMap<>();
            rangeHeader.put("Range", "bytes=0-62");
            Resp range = req(client, "GET",
                    base + "/files/0/" + enc("二进制.bin"), null, adminToken, rangeHeader);
            // 206 Partial Content 表示服务器按范围返回了部分内容。
            check("Range 返回 206", range.status == 206);
            // body.length 应为 63；Content-Range 形如 "bytes 0-62/2048"。
            check("Content-Range 正确", range.body.length == 63
                    && range.header("Content-Range").startsWith("bytes 0-62/2048"));

            // 先取第一次下载返回的 ETag，再把它放进 If-None-Match 发起条件请求。
            Map<String, String> etagHeader = new LinkedHashMap<>();
            String etag = text.header("ETag");
            etagHeader.put("If-None-Match", etag);
            Resp cached = req(client, "GET",
                    base + "/files/0/" + enc("文档") + "/" + enc("说明.txt"),
                    null, adminToken, etagHeader);
            // 304 Not Modified 表示缓存仍然有效，服务器不重复传输文件内容。
            check("ETag 命中返回 304", cached.status == 304 && etag != null);

            // ?thumb=1 请求图片缩略图；服务端把 PNG 转成 JPEG 以减小体积。
            Resp thumb = req(client, "GET",
                    base + "/files/0/" + enc("照片") + "/" + enc("样张.png") + "?thumb=1",
                    null, adminToken, null);
            check("图片缩略图", thumb.status == 200
                    && "image/jpeg".equals(thumb.header("Content-Type")));

            // %2e%2e%2f 解码后是 ../，即尝试用编码后的点斜杠跳出共享目录。
            Resp traversal = req(client, "GET",
                    base + "/files/0/%2e%2e%2f%2e%2e%2fMain.java", null, adminToken, null);
            // 403 表示明确禁止，404 表示规范化后找不到；两者都算成功阻止。
            check("路径穿越被阻止", traversal.status == 403 || traversal.status == 404);

            // /api/usage 不需要登录，返回服务运行时长统计。
            Resp usage = req(client, "GET", base + "/api/usage", null, null, null);
            check("服务时长接口", usage.status == 200 && usage.text().contains("session"));

            // 设备状态接口：同一个客户端 IP 首次访问后应处于 ACTIVE。
            Resp deviceMe = req(client, "GET", base + "/api/device/me", null, null, null);
            check("设备状态接口", deviceMe.status == 200
                    && deviceMe.text().contains("ACTIVE"));

            // 二维码登录：直接取服务端当前令牌，模拟手机扫码后提交。
            String qrToken = server.qr.token();
            Resp qrLogin = req(client, "POST", base + "/api/auth/qr-login",
                    Json.stringify(Json.obj("token", qrToken)), null, null);
            check("扫码免密登录 200", qrLogin.status == 200);
            Map<String, Object> qrData = Json.parseObject(qrLogin.text());
            String guestToken = Json.getString(qrData, "token", "");
            // 扫码登录签发的角色必须是 guest，不能是 admin。
            check("扫码登录返回 guest 角色",
                    "guest".equals(Json.getString(Json.getObject(qrData, "user"), "role", "")));
            Resp guestMe = req(client, "GET", base + "/api/auth/me", null, guestToken, null);
            // 响应文本里的引号需要转义，所以用 \"role\":\"guest\" 做子串匹配。
            check("访客会话可用", guestMe.status == 200
                    && guestMe.text().contains("\"role\":\"guest\""));
            Resp guestChange = req(client, "POST", base + "/api/auth/change-password",
                    Json.stringify(Json.obj("old_password", "", "new_password", "Whatever#1")),
                    guestToken, null);
            // 访客只读，修改密码接口应返回 403 Forbidden。
            check("访客禁止改密", guestChange.status == 403);

            // 刷新二维码后旧令牌失效
            // 先保存旧令牌，再调用 regenerate 换新；随后用旧值登录应失败。
            String oldQr = server.qr.token();
            server.qr.regenerate();
            Resp staleQr = req(client, "POST", base + "/api/auth/qr-login",
                    Json.stringify(Json.obj("token", oldQr)), null, null);
            check("刷新后旧二维码失效", staleQr.status == 401);

            // 修改密码：必须先通过旧密码校验，成功后旧密码立即不可用。
            Resp change = req(client, "POST", base + "/api/auth/change-password",
                    Json.stringify(Json.obj("old_password", adminPwd,
                            "new_password", "Final#67890")), adminToken, null);
            check("修改密码成功", change.status == 200);
            Resp relogin = req(client, "POST", base + "/api/auth/login",
                    Json.stringify(Json.obj("username", "admin", "password", "Final#67890")),
                    null, null);
            check("新密码可登录", relogin.status == 200);

            // 设备暂停 / 恢复
            // 直接操作服务端设备表，把本机 IP 设为 PAUSED，模拟管理员在控制台暂停。
            server.devices.setState("127.0.0.1", Devices.State.PAUSED);
            Resp pausedList = req(client, "GET", base + "/api/list", null, adminToken, null);
            // 423 Locked：设备被暂停，业务 API 暂不可用。
            check("暂停设备后 API 返回 423", pausedList.status == 423);
            Resp pausedHome = req(client, "GET", base + "/", null, null, null);
            // 但首页仍可加载，便于显示“已暂停”的提示页面。
            check("暂停设备仍可加载页面", pausedHome.status == 200);
            Resp pausedStatus = req(client, "GET", base + "/api/device/me", null, null, null);
            // 设备自身状态查询是例外，必须允许，否则页面无法得知被暂停。
            check("暂停设备可查询自身状态", pausedStatus.status == 200
                    && pausedStatus.text().contains("PAUSED"));
            server.devices.setState("127.0.0.1", Devices.State.ACTIVE);
            Resp resumed = req(client, "GET", base + "/api/list", null, adminToken, null);
            check("恢复设备后 API 正常", resumed.status == 200);

            // 设备禁用 / 启用
            // DISABLED 比 PAUSED 更严格：连首页都不允许访问。
            server.devices.setState("127.0.0.1", Devices.State.DISABLED);
            Resp disabledList = req(client, "GET", base + "/api/list", null, adminToken, null);
            check("禁用设备后 API 返回 403", disabledList.status == 403);
            Resp disabledHome = req(client, "GET", base + "/", null, null, null);
            check("禁用设备后页面也被拒绝", disabledHome.status == 403);
            // 恢复为 ACTIVE，避免影响后续断言。
            server.devices.setState("127.0.0.1", Devices.State.ACTIVE);

            // 退出登录：请求体用空 JSON 对象 "{}"，服务端据此注销当前令牌。
            Resp logout = req(client, "POST", base + "/api/auth/logout", "{}", adminToken, null);
            check("退出登录", logout.status == 200);
            Resp afterLogout = req(client, "GET", base + "/api/auth/me", null, adminToken, null);
            check("退出后令牌失效", afterLogout.status == 401);

            // 设备 / 资源监控
            check("设备列表记录客户端", server.devices.size() >= 1);
            // 用共享根目录作为磁盘查询路径；hostIp 只用于展示。
            Monitor monitor = new Monitor(server, root, "127.0.0.1");
            Monitor.Sample monitorSample = monitor.sample();
            check("资源采样：内存总量 > 0", monitorSample.memTotal > 0);
            check("资源采样：线程数 > 0", monitorSample.threads > 0);
            check("资源采样：磁盘总量 > 0", monitorSample.diskTotal > 0);

            // HEAD 请求不返回 body
            // HEAD 与 GET 语义相同，但服务器只返回响应头，body 长度必须为 0。
            Resp head = req(client, "HEAD", base + "/static/style.css", null, null, null);
            check("HEAD 返回 200 且无 body", head.status == 200 && head.body.length == 0);
        } finally {
            // 无论断言是否失败都要停止服务器，释放端口和后台线程。
            server.stop();
        }
    }

    // ------------------------------------------------------------------
    // HTTP 辅助
    // ------------------------------------------------------------------

    /**
     * HTTP 响应的简化快照。
     * <p>
     * 只保留测试关心的三部分：状态码、原始字节 body、响应头。
     * 这是 private 静态内部类，成员默认可见性，仅在本文件内部使用。
     */
    private static final class Resp {
        /** HTTP 状态码，例如 200、401、404。 */
        int status;
        /** 响应体原始字节；HEAD 请求时长度为 0。 */
        byte[] body;
        /** 响应头集合；HttpHeaders 的键名大小写不敏感。 */
        HttpHeaders headers;

        /**
         * 把响应体按 UTF-8 解码成字符串。
         *
         * @return 文本形式的响应体
         */
        String text() {
            // 服务端统一使用 UTF-8，这里必须用同样的编码，否则中文会乱码。
            return new String(body, StandardCharsets.UTF_8);
        }

        /**
         * 读取第一个同名响应头。
         *
         * @param name 头名称，例如 Content-Type、ETag
         * @return 头值；不存在时返回空字符串
         */
        String header(String name) {
            // firstValue 返回 Optional<String>，orElse("") 在缺失时提供默认值。
            return headers.firstValue(name).orElse("");
        }
    }

    /**
     * 发送一次 HTTP 请求并读取完整响应。
     *
     * @param client  复用的 HttpClient
     * @param method  HTTP 方法，如 GET、POST、HEAD
     * @param url     完整 URL
     * @param json    请求体；为 null 表示不带 body
     * @param token   Bearer 令牌；为 null 或空表示匿名请求
     * @param headers 额外请求头；可为 null
     * @return 包含状态码、body、响应头的 Resp
     * @throws IOException          网络错误或连接失败
     * @throws InterruptedException 等待响应时线程被中断
     */
    private static Resp req(HttpClient client, String method, String url,
                            String json, String token, Map<String, String> headers)
            throws IOException, InterruptedException {
        // 建造者模式：URI.create 把字符串解析成 URI，非法 URL 会抛 IllegalArgumentException。
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url));
        if (token != null && !token.isEmpty()) {
            // Bearer 是标准的令牌认证方案，服务端从 Authorization 头读取。
            builder.header("Authorization", "Bearer " + token);
        }
        if (headers != null) {
            // Map.forEach 接收 BiConsumer；builder::header 是方法引用，
            // 等价于 (k, v) -> builder.header(k, v)，把每个请求头写入 builder。
            headers.forEach(builder::header);
        }
        if (json != null) {
            // 有 JSON 请求体时声明 Content-Type，并用 ofString 构造 UTF-8 字节发布器。
            builder.header("Content-Type", "application/json; charset=utf-8");
            builder.method(method, HttpRequest.BodyPublishers.ofString(json,
                    StandardCharsets.UTF_8));
        } else {
            // 没有请求体时用 noBody()，GET/HEAD 必须这样设置。
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        // send 是同步调用，直到响应完全到达才返回；BodyHandlers.ofByteArray()
        // 表示把响应体收集成 byte[]，便于同时处理文本和二进制。
        HttpResponse<byte[]> response = client.send(builder.build(),
                HttpResponse.BodyHandlers.ofByteArray());
        // 把 JDK 响应对象转换成测试用的简单 Resp。
        Resp r = new Resp();
        r.status = response.statusCode();
        r.body = response.body();
        r.headers = response.headers();
        return r;
    }

    /**
     * 对查询参数做 URL 编码。
     *
     * @param text 原始文本（可能含中文、空格、斜杠）
     * @return 百分号编码后的文本，空格统一为 %20
     */
    private static String enc(String text) {
        // URLEncoder 按 application/x-www-form-urlencoded 规则编码，空格会变成 "+"；
        // 这里再替换成 %20，因为 URL 路径/查询中 %20 更通用。
        return java.net.URLEncoder.encode(text, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    /**
     * 递归删除本次测试创建的临时目录。
     * <p>
     * 清理失败不影响测试结果，因此所有异常都被吞掉。
     */
    private static void cleanup() {
        try {
            // 只有目录确实存在时才遍历，避免对 null 或不存在的路径调用 Files.walk。
            if (tempBase != null && Files.exists(tempBase)) {
                // Files.walk 返回深度优先的 Stream<Path>，包含 tempBase 自身；
                // try-with-resources 保证遍历结束后关闭底层目录句柄。
                try (var stream = Files.walk(tempBase)) {
                    // var 让编译器推断类型为 Stream<Path>。
                    // 逆序排列使子文件/子目录先于父目录被删除，否则父目录非空会删除失败。
                    stream.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            // deleteIfExists 在文件不存在时不抛异常，适合清理竞态。
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Windows 上文件可能仍被占用
                        }
                    });
                }
            }
        } catch (Exception ignored) {
            // 清理失败不影响测试结果
        }
    }
}
