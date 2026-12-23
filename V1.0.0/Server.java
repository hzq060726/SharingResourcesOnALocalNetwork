/*
 * 文件：Server.java（HTTP 文件共享服务器）
 * <p>
 * 一、这个文件是做什么的
 * <p>
 * 它用 JDK 自带的 {@code com.sun.net.httpserver.HttpServer} 启动一个局域网 Web 服务，
 * 浏览器访问后可以看到登录页，登录成功后浏览、搜索、预览、下载“共享目录”中的文件。
 * 整个项目没有使用 Spring 等 Web 框架，HTTP 服务器的创建、路由分发、请求解析、
 * 响应输出都在本文件中完成，适合用来观察“一个 Web 服务器到底做了哪些事”。
 * <p>
 * 二、它在项目中的位置
 * <p>
 * 项目入口是 Main.java：Main 解析命令行参数并构造 Config，然后创建 Server 并调用
 * {@link #start()}。图形界面由 ConsoleFrame.java 负责，它同样持有 Server 对象，
 * 并通过 Server 暴露的方法（baseUrl、netIn、netOut、resetAdminPassword 等）展示状态。
 * Monitor.java 负责定时采集运行数据，TestSuite.java 是自动化测试。
 * <p>
 * 本文件依赖的同项目类：
 * <ul>
 *   <li>Config：保存 host、port、共享根目录 roots、webDir、限速、隐藏文件规则等配置。</li>
 *   <li>Auth：账号、密码、会话（token）与使用时长统计；本文件通过 Auth.AuthService 使用它。</li>
 *   <li>Devices：设备（按 IP 识别）状态管理，支持 ACTIVE / PAUSED / DISABLED。</li>
 *   <li>QrCode：生成与校验扫码登录令牌。</li>
 *   <li>Json：极简 JSON 序列化/解析工具，本文件用它读写 JSON 请求与响应。</li>
 * </ul>
 * <p>
 * 三、主要类与方法概览
 * <ul>
 *   <li>{@link Server}：服务器门面，负责生命周期（start/stop/close）、线程池、统计计数。</li>
 *   <li>{@link Handler}（内部类）：HttpServer 的回调入口，每个请求调用一次 handle。</li>
 *   <li>{@link Ctx}（内部类）：一次请求的上下文，封装路由分发、鉴权、各类 API 与文件输出。</li>
 *   <li>{@link CountingOutputStream}（内部类）：统计响应字节数的输出流包装器。</li>
 * </ul>
 * 关键方法：{@code Ctx#run()} 是总路由；{@code handleAuth/handleLogin/handleQrLogin}
 * 处理登录；{@code handleList/handleSearch/handleInfo/handleFile} 处理业务 API；
 * {@code serveFile} 负责带 Range 的文件下载；{@code safeJoin} 负责阻止目录穿越。
 * <p>
 * 四、阅读顺序建议
 * <p>
 * 先看类顶部的字段与构造器，理解“服务器由哪些部件组成”；再看 Ctx.run() 的路由骨架；
 * 然后按兴趣深入某个 handleXxx 方法；最后看文件流与路径安全工具。
 * <p>
 * 五、给初学者的提示
 * <p>
 * 本文件用到了不少“超出基础语法”的 JDK API：HttpServer/HttpExchange、线程池、
 * lambda、方法引用、泛型集合、Stream 风格的 FileVisitor、try-with-resources、
 * 受检异常、NIO Path/Files、AtomicLong、volatile、synchronized、正则、URL 编码、
 * 字节与位运算等。注释会在第一次出现的地方逐条解释“这一行在做什么、为什么这样写”。
 */

// com.sun.net.httpserver.* 是 JDK 内置的轻量 HTTP 服务器 API（属于 jdk.httpserver 模块）。
// 它负责监听端口、解析 HTTP 报文、把请求包装成 HttpExchange，并回调我们写的 Handler。
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
// java.awt.* 与 javax.imageio 只用于“图片缩略图”：读取原图、缩放、再编码成 JPEG。
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
// java.io：字节流与文件随机读取。HTTP 的请求体/响应体本质上都是字节流。
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
// java.net：网络地址、套接字地址、URI 以及 URL 百分号编解码。
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
// java.nio.charset.StandardCharsets 提供 UTF-8 等标准字符集常量，避免手写编码名出错。
import java.nio.charset.StandardCharsets;
// java.nio.file（NIO.2）：比 java.io.File 更现代的文件/目录 API。
// Path 表示路径，Files 提供静态工具方法，SimpleFileVisitor 用于目录树遍历。
import java.nio.file.FileVisitResult;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
// java.util：集合框架。List/Map/Set 在这里都只作为“容器”使用。
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
// java.util.concurrent：线程池与原子计数器。HTTP 请求由多个工作线程并发处理。
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
// Consumer<String> 是一个“接收一个参数、不返回结果”的函数式接口，用来注入日志输出方式。
import java.util.function.Consumer;
import javax.imageio.ImageIO;

/**
 * 轻量级局域网文件服务器（对应 Python 项目的 server.py）
 * ======================================================
 * 使用 JDK 自带的 com.sun.net.httpserver.HttpServer，零 Web 框架：
 *
 *   GET  /                         登录页（无需登录）
 *   GET  /static/*                 前端 CSS / JS
 *   POST /api/auth/login           账号密码登录
 *   POST /api/auth/qr-login        扫码免密登录（Java 版新增）
 *   GET  /api/auth/me              当前会话
 *   POST /api/auth/change-password 修改密码
 *   POST /api/auth/logout          退出登录
 *   GET  /api/usage                服务时长
 *   GET  /api/device/me            当前设备状态（Java 版新增）
 *   GET  /api/list?path=           目录列表
 *   GET  /api/search?q=            文件名搜索
 *   GET  /api/info                 服务器信息
 *   GET  /files/{root}/{rel}       文件下载 / 预览（支持 Range）
 *   GET  /files/{root}/{rel}?thumb=1  图片缩略图
 *
 * 设备状态在进入路由前统一检查：PAUSED 只放行页面与状态查询，
 * DISABLED 连页面都会被拒绝，避免被禁用设备继续消耗资源。
 * <p>
 * 线程模型：HttpServer 只负责“接收连接”，真正的请求处理交给一个固定大小的线程池。
 * 因此同一个 Server 对象会被多个线程同时访问；本类中所有可变共享状态都做了相应处理
 * （AtomicLong 原子计数、volatile 可见性标志、synchronized 生命周期方法），
 * 而“一次请求”的数据则放在 Ctx 实例里，天然只被一个线程使用，不需要加锁。
 * <p>
 * 安全要点：所有来自 URL 的相对路径都必须经过 {@link #safeJoin(Path, String)}
 * 检查，防止 {@code ../} 目录穿越与符号链接逃逸；所有写回浏览器的动态内容都设置了
 * {@code X-Content-Type-Options: nosniff}，降低内容嗅探带来的脚本注入风险。
 */
public final class Server implements AutoCloseable {

    /**
     * 可以在浏览器里直接预览的扩展名集合（小写，包含前导点）。
     * <p>
     * 前端根据 {@code /api/list} 返回的 {@code preview} 字段决定是否显示“预览”按钮；
     * 这里只是给前端一个提示，真正的类型判断仍在下载时由 {@link #contentType(Path)} 完成。
     * <p>
     * 线程安全：{@code Set.of(...)} 创建的是不可变集合，初始化后只读，可安全地被多个线程共享。
     */
    // 常见可预览扩展名
    private static final Set<String> PREVIEWABLE = Set.of(
            ".jpg", ".jpeg", ".png", ".gif", ".bmp", ".webp", ".svg", ".ico",
            ".mp4", ".mkv", ".webm", ".avi", ".mov", ".ts", ".flv", ".m4v",
            ".mp3", ".wav", ".ogg", ".m4a", ".aac", ".flac",
            ".txt", ".md", ".log", ".csv", ".json", ".xml", ".yml", ".yaml",
            ".ini", ".conf");

    /**
     * 允许生成缩略图的扩展名集合（小写，包含前导点）。
     * <p>
     * 之所以比 {@link #PREVIEWABLE} 窄，是因为缩略图依赖 ImageIO 解码，
     * 只对常见位图格式可靠；视频/音频/文本不会走缩略图逻辑。
     * 线程安全：不可变集合，只读共享。
     */
    private static final Set<String> THUMBNAILABLE = Set.of(
            ".jpg", ".jpeg", ".png", ".bmp", ".webp", ".gif", ".ico", ".tiff", ".tif");

    /**
     * 扩展名到 HTTP Content-Type 的映射表，例如 {@code .png -> image/png}。
     * <p>
     * 键必须是小写且带点；值遵循 MIME 类型语法，文本类额外声明 {@code charset=utf-8}，
     * 这样浏览器不会用 GBK 等本地编码误读中文。
     * <p>
     * {@code Map.ofEntries(Map.entry(...), ...)} 创建的是不可变 Map（超过 10 组键值对时
     * 不能用 {@code Map.of}，因为它的重载最多 10 对）。不可变意味着初始化后没有写入，
     * 多线程并发读取是安全的。
     */
    private static final Map<String, String> MIME = Map.ofEntries(
            Map.entry(".html", "text/html; charset=utf-8"),
            Map.entry(".htm", "text/html; charset=utf-8"),
            Map.entry(".css", "text/css; charset=utf-8"),
            Map.entry(".js", "text/javascript; charset=utf-8"),
            Map.entry(".json", "application/json; charset=utf-8"),
            Map.entry(".md", "text/plain; charset=utf-8"),
            Map.entry(".txt", "text/plain; charset=utf-8"),
            Map.entry(".log", "text/plain; charset=utf-8"),
            Map.entry(".csv", "text/csv; charset=utf-8"),
            Map.entry(".xml", "application/xml; charset=utf-8"),
            Map.entry(".yml", "text/plain; charset=utf-8"),
            Map.entry(".yaml", "text/plain; charset=utf-8"),
            Map.entry(".ini", "text/plain; charset=utf-8"),
            Map.entry(".conf", "text/plain; charset=utf-8"),
            Map.entry(".jpg", "image/jpeg"),
            Map.entry(".jpeg", "image/jpeg"),
            Map.entry(".png", "image/png"),
            Map.entry(".gif", "image/gif"),
            Map.entry(".bmp", "image/bmp"),
            Map.entry(".webp", "image/webp"),
            Map.entry(".svg", "image/svg+xml"),
            Map.entry(".ico", "image/x-icon"),
            Map.entry(".tiff", "image/tiff"),
            Map.entry(".tif", "image/tiff"),
            Map.entry(".mp4", "video/mp4"),
            Map.entry(".m4v", "video/mp4"),
            Map.entry(".mkv", "video/x-matroska"),
            Map.entry(".webm", "video/webm"),
            Map.entry(".avi", "video/x-msvideo"),
            Map.entry(".mov", "video/quicktime"),
            Map.entry(".ts", "video/mp2t"),
            Map.entry(".flv", "video/x-flv"),
            Map.entry(".wmv", "video/x-ms-wmv"),
            Map.entry(".mp3", "audio/mpeg"),
            Map.entry(".wav", "audio/wav"),
            Map.entry(".ogg", "audio/ogg"),
            Map.entry(".m4a", "audio/mp4"),
            Map.entry(".aac", "audio/aac"),
            Map.entry(".flac", "audio/flac"),
            Map.entry(".pdf", "application/pdf"),
            Map.entry(".zip", "application/zip"),
            Map.entry(".rar", "application/vnd.rar"),
            Map.entry(".7z", "application/x-7z-compressed"));

    /**
     * 文件流每次读写的块大小，单位字节。
     * <p>
     * {@code 16 * 1024} = 16384 字节 = 16 KiB。块太小会增加系统调用次数，
     * 块太大则占用更多堆内存，16 KiB 是常见折中值。限速计算也以它为基准。
     */
    private static final int CHUNK_SIZE = 16 * 1024;
    /** 缩略图最长边的像素上限；原图小于该值时不会放大。 */
    private static final int THUMB_SIZE = 480;
    /**
     * 允许读取的 JSON 请求体最大字节数：64 KiB。
     * <p>
     * 登录、改密等接口只需要很小的 JSON，设置上限可防止恶意客户端发送超大请求
     * 占满内存（一种简单的拒绝服务防护）。
     */
    private static final int MAX_BODY = 64 * 1024;
    /**
     * HTTP 工作线程数量。
     * <p>
     * 线程池固定为 8 个线程，意味着同一时刻最多并发处理 8 个请求；
     * 超出的请求会在队列中等待。文件下载是阻塞式 IO，线程不宜过少也不宜无限多。
     */
    private static final int MAX_WORKERS = 8;
    /** 一次搜索允许消耗的最长时间，单位毫秒；超时后返回已找到的部分结果。 */
    private static final long SEARCH_MAX_MS = 10_000;
    /** 一次搜索最多检查的目录/文件条目数，防止超大磁盘树导致请求长时间占用线程。 */
    private static final int SEARCH_MAX_SCANNED = 200_000;
    /** 一次搜索最多返回的结果条数，避免响应体过大。 */
    private static final int SEARCH_LIMIT = 200;

    /** 全局配置对象；构造时注入，之后只读（其内部字段由 Config 保证不被并发修改）。 */
    public final Config config;
    /** 认证服务：账号校验、token 会话、登录限流都委托给它。线程安全由 Auth 内部保证。 */
    public final Auth.AuthService auth;
    /** 设备管理器：按 IP 记录设备状态与流量，内部使用并发容器，可被多个请求线程共享。 */
    public final Devices devices;
    /** 扫码登录令牌的生成与校验组件；是否启用由配置 {@code qrEnabled} 决定。 */
    public final QrCode qr;
    /** 服务时长统计器，内部持久化到 data/usage.json。 */
    public final Auth.UsageTracker usage;

    /** JDK 内置 HTTP 服务器实例，负责监听端口和接收连接。构造后立即创建，start 后才监听。 */
    private final HttpServer http;
    /** 处理请求的固定大小线程池；HttpServer 每收到一个请求就从中取一个线程执行 Handler。 */
    private final ExecutorService pool;
    /** 日志回调：把日志“输出到哪里”交给外部决定（控制台、Swing 文本区或空实现）。 */
    private final Consumer<String> logger;
    /** 首次启动时自动生成的 admin 初始密码；没有生成新密码时为 null，仅用于界面提示。 */
    private final String initialAdminPassword;
    /**
     * 实际监听端口。
     * <p>
     * 配置里写 0 时表示“让操作系统随机分配一个空闲端口”，因此不能直接用 config.port，
     * 必须从 {@code http.getAddress().getPort()} 读取真实值。
     */
    private final int actualPort;
    /**
     * 累计接收字节数（主要是 JSON 请求体）。
     * <p>
     * AtomicLong 的 addAndGet/get 是原子操作，多个工作线程同时累加不会丢失更新，
     * 也不需要额外加锁。单位：字节。
     */
    private final AtomicLong netIn = new AtomicLong();
    /** 累计发送字节数（响应体），单位字节；同样用 AtomicLong 保证并发安全。 */
    private final AtomicLong netOut = new AtomicLong();
    /**
     * 服务是否正在运行。
     * <p>
     * volatile 保证“一个线程写入、另一个线程立刻能看到”，但不保证复合操作原子性；
     * 这里只做布尔标志，配合 start/stop 上的 synchronized 使用，已经足够。
     * 默认值 false（Java 字段的默认布尔值）。
     */
    private volatile boolean running;

    /**
     * 构造服务器对象：装配认证、设备、二维码、线程池等组件，并创建（但不启动）HTTP 服务器。
     * <p>
     * 构造阶段就会绑定地址和端口，因此端口被占用等问题会在这里以 IOException 暴露出来，
     * 而不是等到 {@link #start()} 才失败。构造函数不会开始接收请求。
     *
     * @param config 服务器配置，提供监听地址、端口、共享根目录、Web 目录、限速（KB/s）等参数；不能为 null
     * @param logger 日志回调，可以为 null；为 null 时使用一个“什么都不做”的空实现
     * @throws IOException 创建 HttpServer 失败时抛出，例如端口被占用或地址不可用
     */
    public Server(Config config, Consumer<String> logger) throws IOException {
        this.config = config;
        // 三元运算符：logger 为 null 时，赋值一个“接收字符串但方法体为空”的 lambda。
        // s -> { } 等价于匿名类 new Consumer<String>() { public void accept(String s) { } }，
        // 这样后续调用 logger.accept(...) 永远不需要判空。
        this.logger = logger == null ? s -> { } : logger;
        // 认证服务的数据（账号、会话）存放在 data 目录下；构造时可能读取已有文件。
        this.auth = new Auth.AuthService(config.dataDir);
        // ensureAdmin 会在没有任何账号时创建 admin 并返回初始密码；已有账号时返回 null。
        this.initialAdminPassword = auth.ensureAdmin(config.resetAdminPassword);
        this.devices = new Devices();
        this.qr = new QrCode(config.qrEnabled);

        // 先赋给局部变量：如果创建失败，catch 里可以清理已创建的 devices，避免资源泄漏。
        HttpServer created;
        try {
            // InetSocketAddress(host, port) 表示“要绑定的 IP + 端口”。
            // 第二个参数 64 是 TCP 连接等待队列（backlog）长度：操作系统最多排队 64 个
            // 尚未被 accept 的连接，超出后新连接可能被拒绝。
            created = HttpServer.create(
                    new InetSocketAddress(config.host, config.port), 64);
        } catch (IOException e) {
            // 绑定失败时把已经打开的 devices 关掉，再把异常原样抛给调用者。
            devices.close();
            throw e;
        }
        this.http = created;
        // createContext 注册“路径前缀 -> 处理器”。"/" 匹配所有路径，
        // 因此所有请求都会进入 Handler，再由 Ctx.run() 做更细的路由分发。
        this.http.createContext("/", new Handler());
        // 创建固定大小线程池。第二个参数是 ThreadFactory：线程池需要新线程时回调它，
        // 这里自定义线程名便于调试，并设置 daemon=true，
        // 表示这些线程不会阻止 JVM 退出（主程序结束时进程可以正常关闭）。
        this.pool = Executors.newFixedThreadPool(MAX_WORKERS, r -> {
            Thread t = new Thread(r, "http-worker");
            t.setDaemon(true);
            return t;
        });
        // 把线程池交给 HttpServer：它每收到一个请求，就向线程池提交一个任务执行 Handler。
        this.http.setExecutor(pool);
        // 读取实际绑定的端口：配置为 0 时由操作系统分配，所以必须回读。
        this.actualPort = http.getAddress().getPort();
        // Path.resolve 用于拼接路径：dataDir 与 "usage.json" 合成 dataDir/usage.json。
        this.usage = new Auth.UsageTracker(config.dataDir.resolve("usage.json"));
    }

    // ------------------------------------------------------------------
    // 生命周期
    // ------------------------------------------------------------------

    /**
     * 启动 HTTP 服务，开始监听端口并接收请求。
     * <p>
     * synchronized 修饰实例方法，相当于以 this 为锁：多个线程同时调用时，
     * 同一时刻只有一个线程能进入，避免重复 start。重复调用是安全的：
     * 已经运行时再次调用不会做任何事。
     * <p>
     * 副作用：启动后台监听线程、打印一条启动日志。
     */
    public synchronized void start() {
        // 只在“尚未运行”时启动，保证 start 的幂等性。
        if (!running) {
            // http.start() 之后，HttpServer 才开始 accept 连接并把请求交给线程池。
            http.start();
            running = true;
            log("服务已启动：" + baseUrl() + "  共享根目录：" + config.primaryRoot());
        }
    }

    /**
     * 停止服务并释放资源。可重复调用（幂等）。
     * <p>
     * 顺序说明：先停 HTTP 接收，再关统计与设备管理器，最后强制关闭线程池。
     * synchronized 与 start 使用同一把锁，避免“一边启动一边停止”的竞争。
     * <p>
     * 副作用：关闭 usage、devices，并中断线程池中正在执行的任务。
     */
    public synchronized void stop() {
        // 只有正在运行时才需要停止 HTTP 服务器；未运行时跳过，保证重复调用安全。
        if (running) {
            // 参数 1 表示最多等待 1 秒，让正在处理的请求有机会结束，然后关闭服务器。
            http.stop(1);
            running = false;
            log("服务已停止");
        }
        // 即使当前未运行也执行清理，保证多次 stop 不会遗漏持久化文件的关闭。
        usage.close();
        devices.close();
        // shutdownNow 会停止接收新任务，并 interrupt 正在执行的任务。
        pool.shutdownNow();
    }

    /**
     * 实现 AutoCloseable 接口，使 Server 可以用于 try-with-resources：
     * 代码块结束时自动调用 close()，从而自动 stop()。
     * <p>
     * 副作用：等同于调用 {@link #stop()}。
     */
    @Override
    public void close() {
        stop();
    }

    /** 返回服务当前是否正在运行。读取 volatile 字段，无需加锁。 */
    public boolean running() {
        return running;
    }

    /** 返回实际监听端口（配置为 0 时是操作系统分配的端口）。 */
    public int port() {
        return actualPort;
    }

    /**
     * 返回首次启动时生成的 admin 初始密码，供界面提示用户。
     * 若账号已存在或未生成新密码，可能返回 null。
     */
    public String initialAdminPassword() {
        return initialAdminPassword;
    }

    /** 返回仅本机可访问的 URL，固定使用回环地址 127.0.0.1。 */
    public String localUrl() {
        return "http://127.0.0.1:" + actualPort + "/";
    }

    /** 返回局域网内其他设备可访问的 URL，主机名由 Config.getLanIp() 探测。 */
    public String baseUrl() {
        return "http://" + Config.getLanIp() + ":" + actualPort + "/";
    }

    /** 返回扫码登录链接（已包含令牌）；二维码内容就是这段 URL。 */
    public String qrLoginUrl() {
        return qr.loginUrl(baseUrl());
    }

    /** 返回累计接收字节数（字节）。AtomicLong.get 是原子读取。 */
    public long netIn() {
        return netIn.get();
    }

    /** 返回累计发送字节数（字节）。 */
    public long netOut() {
        return netOut.get();
    }

    /**
     * 重置 admin 密码并返回新的初始密码，同时写日志。
     *
     * @return 新生成的明文初始密码，供界面展示给管理员
     */
    public String resetAdminPassword() {
        String pwd = auth.resetAdminPassword();
        log("已重置 admin 初始密码，首次登录仍需修改");
        return pwd;
    }

    /**
     * 把一条日志交给外部注入的 logger。
     * <p>
     * 用 try/catch 包住回调：日志实现（例如 Swing 组件）可能抛异常，
     * 但日志失败绝不能影响 HTTP 服务本身，因此这里吞掉异常（ignored）。
     *
     * @param message 日志文本，不能为 null（调用方保证）
     */
    private void log(String message) {
        try {
            logger.accept(message);
        } catch (Exception ignored) {
            // 日志消费者不应影响服务
        }
    }

    // ------------------------------------------------------------------
    // 请求处理器
    // ------------------------------------------------------------------

    /**
     * HttpServer 的请求回调。
     * <p>
     * 内部类（非 static）意味着每个 Handler 实例都隐式持有外部 Server 的引用，
     * 因此可以直接访问 devices、clientIp 等成员。HttpServer 会在线程池的某个线程中
     * 调用 {@link #handle(HttpExchange)}，每个请求调用一次。
     */
    private final class Handler implements HttpHandler {
        /**
         * 处理一次 HTTP 交换（request + response）。
         * <p>
         * 步骤：识别客户端 IP -> 更新设备记录 -> 创建请求上下文 Ctx -> 交给 Ctx.run()。
         * 这里不写 try/catch，因为 Ctx.run() 内部已经统一兜底并负责关闭 exchange。
         *
         * @param exchange JDK 提供的请求/响应对象，包含方法、URI、请求头、请求体、响应体
         */
        @Override
        public void handle(HttpExchange exchange) {
            // 从 TCP 连接的对端地址提取 IP，并统一格式（例如 IPv6 映射地址转 IPv4）。
            String ip = clientIp(exchange);
            // touch 会“登记或刷新”该 IP 对应设备，并返回设备对象本身（不是副本）；
            // getFirst 取同名请求头中的第一个值，这里用来记录浏览器 User-Agent。
            Devices.Device device = devices.touch(ip,
                    exchange.getRequestHeaders().getFirst("User-Agent"));
            // 把本次请求涉及的所有状态装进 Ctx，避免在方法之间传递大量参数。
            Ctx ctx = new Ctx(exchange, device, ip);
            ctx.run();
        }
    }

    /**
     * 单次请求的上下文。
     * <p>
     * 生命周期：Handler 为每个请求 new 一个 Ctx，run() 结束后即被丢弃。
     * 因此 Ctx 中的可变字段（inBytes、responded、token、session）只会被当前工作线程访问，
     * 不需要 synchronized；不同请求之间也不会互相干扰。
     */
    private final class Ctx {
        /** 本次请求对应的 HttpExchange，用于读取请求、设置响应头、写响应体。 */
        private final HttpExchange ex;
        /**
         * 本次请求对应的设备对象（与 Devices 表中是同一个对象，不是副本）。
         * 其他请求线程或管理界面可能同时修改它，因此其状态字段用 volatile 保证可见性。
         */
        private final Devices.Device device;
        /** 客户端 IP，用于限流、设备绑定与日志。 */
        private final String ip;
        /** 大写的 HTTP 方法（GET/POST/HEAD...），统一大小写便于比较。 */
        private final String method;
        /** 是否为 HEAD 请求：HEAD 只返回响应头，不返回响应体。 */
        private final boolean head;
        /** 请求 URI，包含 path 与 query 两部分。 */
        private final URI uri;
        /** 解析后的查询参数（已做 URL 解码）；同名参数保留第一个值。 */
        private final Map<String, String> query;
        /** 包装过的响应输出流，写出的字节会被自动计数。 */
        private final CountingOutputStream body;
        /** 本次请求读取到的请求体字节数，用于统计 netIn。默认 0。 */
        private long inBytes;
        /** 是否已经发送过响应；HTTP 协议要求一次请求只能有一个响应，用它防止重复输出。默认 false。 */
        private boolean responded;
        /** 本次请求使用的会话令牌（可能来自 Authorization 头或 URL 参数）。默认 null。 */
        private String token;
        /** 令牌校验通过后的会话对象；未登录或令牌无效时为 null。默认 null。 */
        private Auth.Session session;

        /**
         * 创建请求上下文并解析基础信息。
         *
         * @param ex     本次请求的 HttpExchange
         * @param device 设备快照
         * @param ip     客户端 IP
         */
        Ctx(HttpExchange ex, Devices.Device device, String ip) {
            this.ex = ex;
            this.device = device;
            this.ip = ip;
            // getRequestMethod 理论上不会为 null，这里仍做防御：null 当作 GET；
            // toUpperCase(Locale.ROOT) 用“无语言环境”的规则转大写，避免土耳其语等
            // 特殊区域设置把 i 转成带点的 İ，导致 "POST" 比较失败。
            this.method = ex.getRequestMethod() == null ? "GET"
                    : ex.getRequestMethod().toUpperCase(Locale.ROOT);
            this.head = "HEAD".equals(method);
            this.uri = ex.getRequestURI();
            // getRawQuery() 返回 "?" 之后、未解码的原始字符串（可能为 null）。
            // 例如 "path=a%20b&root=0"，交给 parseQuery 拆分并解码。
            this.query = parseQuery(uri.getRawQuery());
            // getResponseBody() 是服务器写回数据的输出流；用计数包装器包一层，
            // 之后所有写入都会自动累加，无需在每个 send 方法里手工统计。
            this.body = new CountingOutputStream(ex.getResponseBody());
        }

        /**
         * 处理本次请求的总入口，负责“路由分发”和统一异常/资源处理。
         * <p>
         * 这里用一串 if/else if 代替框架的路由表：先判断路径前缀，再调用对应的 handleXxx。
         * 主要顺序为：读取路径 -> 校验 HTTP 方法 -> 设备禁用/暂停检查 -> 无需登录的接口
         * -> 静态页面 -> 校验登录 -> 需要登录的业务接口。
         * <p>
         * 异常策略：
         * <ul>
         *   <li>IOException：多为客户端提前断开（手机浏览器常见），静默处理。</li>
         *   <li>其他 Exception：记录日志；若还没发送响应，则返回 500。</li>
         * </ul>
         * finally 中统一累计流量并关闭 exchange，保证连接资源一定被释放。
         * <p>
         * 线程安全：Ctx 只属于一个线程，字段无需加锁；它调用的 auth/devices 自身线程安全。
         */
        void run() {
            // 最外层 try 包住整个请求处理，任何未捕获异常都不会把工作线程“炸掉”。
            try {
                // getPath() 返回已解码的路径部分，不含查询字符串；例如 "/api/list"。
                String path = uri.getPath();
                // 某些客户端可能发送空路径（如 "http://host"），统一按根路径处理。
                if (path == null || path.isEmpty()) {
                    path = "/";
                }

                // 只支持 GET、HEAD、POST 三种方法；PUT/DELETE 等一律返回 405 Method Not Allowed。
                // 405 的语义是“服务器认识这个方法，但该资源不支持它”。
                if (!method.equals("GET") && !method.equals("HEAD")
                        && !method.equals("POST")) {
                    sendError(405, "不支持的请求方法");
                    return;
                }

                // DISABLED 优先级最高：连登录页和静态资源都不给，直接返回 403。
                if (device.state == Devices.State.DISABLED) {
                    denyDisabled(path);
                    return;
                }

                // 判断是否为“页面/前端资源”请求：根路径、index.html 或以 /static/ 开头。
                // 这些请求不需要登录，否则用户连登录页都打不开。
                boolean staticRequest = path.equals("/") || path.equals("/index.html")
                        || path.startsWith("/static/");
                // PAUSED（暂停）介于正常与禁用之间：只允许页面、设备状态查询和服务时长查询，
                // 其余 API 与文件访问返回 423 Locked，提示管理员恢复。
                if (device.state == Devices.State.PAUSED) {
                    boolean allowed = staticRequest
                            || path.equals("/api/device/me")
                            || path.equals("/api/usage");
                    // 不在白名单内：返回 423 Locked，并附带状态供前端显示提示。
                    if (!allowed) {
                        sendJson(423, Json.obj(
                                "ok", false,
                                "error", "此设备已被管理员暂停，请在管理控制台恢复",
                                "state", "PAUSED"));
                        return;
                    }
                }

                // ---- 以下为无需登录即可访问的接口 ----
                // 认证相关路径统一交给 handleAuth，由它内部的 switch 再细分。
                if (path.startsWith("/api/auth/")) {
                    handleAuth(path);
                    return;
                }
                // 服务时长查询：登录页也会显示，因此不要求登录。
                if (path.equals("/api/usage")) {
                    handleUsage();
                    return;
                }
                // 当前设备状态查询：前端轮询它来判断是否被暂停/禁用。
                if (path.equals("/api/device/me")) {
                    handleDeviceMe();
                    return;
                }
                // 登录页与 CSS/JS 等静态资源：直接从 web 目录读取文件返回。
                if (staticRequest) {
                    serveStatic(path);
                    return;
                }

                // ---- 以下接口都必须登录 ----
                // 从 Authorization 头或 ?token= 参数取令牌并校验；失败返回 null。
                session = currentSession();
                // 没有有效会话：返回 401 Unauthorized，要求先登录。
                if (session == null) {
                    sendError(401, "请先登录");
                    return;
                }
                // 把用户名/角色写回设备记录，管理控制台就能看到“这台设备当前是谁”。
                devices.attachUser(ip, session.username, session.role, session.guest);

                // 业务路由：目录列表、搜索、服务器信息、文件下载/预览。
                if (path.equals("/api/list")) {
                    handleList();
                } else if (path.equals("/api/search")) {
                    handleSearch();
                } else if (path.equals("/api/info")) {
                    handleInfo();
                } else if (path.startsWith("/files/")) {
                    handleFile(path);
                } else {
                    // 以上都不匹配：资源不存在。
                    sendError(404, "未找到资源");
                }
            } catch (IOException e) {
                // 客户端断开是手机浏览器常见行为，静默处理
            } catch (Exception e) {
                // 记录异常类型与消息，便于排查；不要直接把堆栈返回给浏览器，避免泄露内部信息。
                log("请求处理异常：" + e.getClass().getSimpleName() + " " + e.getMessage());
                try {
                    // responded 为 true 说明响应头和部分响应体已经发出，此时再写会破坏协议，
                    // 因此只在“尚未响应”时补一个 500。
                    if (!responded) {
                        sendError(500, "服务器内部错误");
                    }
                } catch (IOException ignored) {
                    // 已无法响应
                }
            } finally {
                // finally 无论成功、失败还是提前 return 都会执行，适合做统一收尾。
                // 把本次读取的请求体字节累加到全局计数器（原子操作，支持并发）。
                netIn.addAndGet(inBytes);
                // 读取计数流当前累计的响应字节数。
                long out = body.count();
                netOut.addAndGet(out);
                // 同时记到“这台设备”的流量统计里，供管理界面展示。
                devices.recordBytes(ip, inBytes, out);
                try {
                    // 关闭 exchange：释放底层连接、请求体与响应体资源。
                    // HTTP/1.1 keep-alive 下，关闭表示本次交换结束，连接可能被复用。
                    ex.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
        }

        // --------------------------------------------------------------
        // 认证 API
        // --------------------------------------------------------------

        /**
         * 认证接口的二级路由。
         * <p>
         * 使用 Java 14+ 的 switch 表达式（箭头形式 {@code case X -> ...}）：
         * 每个分支只写一条语句，不会“贯穿”到下一个分支，因此不需要 break；
         * 末尾的 default 处理所有未知的认证路径。
         * 字符串 switch 在编译后会先比较 hashCode 再比较内容，逻辑上等价于 equals。
         *
         * @param path 已经确认以 "/api/auth/" 开头的请求路径
         * @throws IOException 写响应失败（通常是客户端断开）
         */
        private void handleAuth(String path) throws IOException {
            // 按路径选择具体处理逻辑；每个 case 处理一种认证操作。
            switch (path) {
                // 账号密码登录。
                case "/api/auth/login" -> handleLogin();
                // 扫码免密登录（Java 版新增）。
                case "/api/auth/qr-login" -> handleQrLogin();
                // 修改密码（必须已登录且不是扫码访客）。
                case "/api/auth/change-password" -> handleChangePassword();
                // 退出登录：吊销令牌。
                case "/api/auth/logout" -> handleLogout();
                // 查询当前登录用户信息。
                case "/api/auth/me" -> handleMe();
                // 注册功能暂未开放：明确返回 403，而不是 404。
                case "/api/auth/register" -> sendError(403,
                        "注册功能将在后续版本开放，请使用管理员分配的账号");
                // 其余 /api/auth/xxx 都视为不存在的认证接口。
                default -> sendError(404, "未找到认证接口");
            }
        }

        /**
         * 处理 {@code POST /api/auth/login}：账号密码登录。
         * <p>
         * 流程：校验方法 -> 登录限流 -> 读取 JSON -> 校验非空 -> 校验账号密码
         * -> 创建会话令牌 -> 绑定设备用户 -> 返回 token 与用户信息。
         * <p>
         * 安全说明：失败时统一返回“账号或密码错误”，不区分“用户不存在”和“密码错误”，
         * 避免攻击者借此枚举账号；失败会累计到限流器，超过阈值暂时封禁该 IP。
         *
         * @throws IOException 读取请求体或写响应失败
         */
        private void handleLogin() throws IOException {
            // 登录必须用 POST：用户名密码放在请求体里，而不是 URL 上，避免被日志/历史记录泄露。
            if (!"POST".equals(method)) {
                sendError(405, "请使用 POST 登录");
                return;
            }
            // allow 返回 false 表示该 IP 最近失败次数过多，直接 429 Too Many Requests。
            if (!auth.limiter.allow(ip)) {
                sendError(429, "登录失败次数过多，请 5 分钟后再试");
                return;
            }
            // 解析 JSON 请求体；失败/为空时返回一个空 Map（而不是 null），后续取值更安全。
            Map<String, Object> req = readJsonBody();
            // Json.getString 在字段缺失或类型不对时返回默认值 ""，再 trim 去掉首尾空白。
            String username = Json.getString(req, "username", "").trim();
            // 密码不能 trim：空格可能是密码的一部分。
            String password = Json.getString(req, "password", "");
            // 任一字段为空都视为参数错误（400 Bad Request）。
            if (username.isEmpty() || password.isEmpty()) {
                sendError(400, "请输入账号和密码");
                return;
            }
            // authenticate 校验密码哈希；成功返回账号信息 Map（含 role 等），失败返回 null。
            Map<String, Object> acct = auth.accounts.authenticate(username, password);
            // 认证失败：记录失败次数并返回 401，不透露具体是账号还是密码错误。
            if (acct == null) {
                // 记录一次失败，用于限流；日志中保留用户名便于管理员排查。
                auth.limiter.recordFail(ip);
                log("登录失败：" + username + " @" + ip);
                sendError(401, "账号或密码错误");
                return;
            }
            // 登录成功：清空该 IP 的失败计数，避免之前的失败影响后续登录。
            auth.limiter.clear(ip);
            // 创建会话令牌。参数：用户名、角色、登录 IP、是否访客。
            // String.valueOf(...) 把 Object 安全转成字符串：若值为 null 会得到 "null" 而不是抛异常。
            String newToken = auth.sessions.create(username,
                    String.valueOf(acct.get("role")), ip, false);
            // 把用户信息附加到设备记录，管理控制台可以看到“谁在使用这台设备”。
            devices.attachUser(ip, username, String.valueOf(acct.get("role")), false);
            log("登录成功：" + username + " @" + ip);
            // 复制一份账号 Map 再补充字段，避免直接修改 auth 内部保存的对象。
            // LinkedHashMap 保持插入顺序，序列化后的 JSON 字段顺序稳定，便于阅读与测试。
            Map<String, Object> user = new LinkedHashMap<>(acct);
            user.put("guest", false);
            // sendJson 会序列化 Map 并写入响应体。令牌同时放在 JSON 中，
            // 前端后续请求通过 Authorization: Bearer <token> 或 ?token= 携带。
            sendJson(200, Json.obj("ok", true, "token", newToken, "user", user));
        }

        /**
         * 处理扫码登录：{@code GET/POST /api/auth/qr-login}。
         * <p>
         * 用户在电脑端看到二维码，手机扫码后打开带令牌的链接，本方法校验令牌并
         * 创建一个 guest 会话。允许 GET 是为了“扫码即打开链接”的便利；
         * POST 则供前端用 JSON 主动提交令牌。
         * <p>
         * 令牌只在本方法校验，成功后立即创建独立会话，令牌本身不会当作会话令牌使用。
         *
         * @throws IOException 读取请求体或写响应失败
         */
        private void handleQrLogin() throws IOException {
            // 同时接受 POST（JSON 体）与 GET（查询参数），其他方法拒绝。
            if (!"POST".equals(method) && !"GET".equals(method)) {
                sendError(405, "请求方法不支持");
                return;
            }
            // 启动参数可以关闭扫码登录；关闭后即使令牌有效也不允许。
            if (!qr.enabled()) {
                sendError(403, "二维码登录已在启动参数中关闭");
                return;
            }
            // 三元运算符：POST 才读取请求体；GET 没有请求体，直接给一个空 Map。
            Map<String, Object> req = "POST".equals(method)
                    ? readJsonBody() : new LinkedHashMap<>();
            String candidate = Json.getString(req, "token", "");
            // 请求体里没有令牌时，回退到 URL 的查询参数。
            if (candidate.isEmpty()) {
                // 请求体里没有令牌时，回退到 URL 的 ?token= 参数。
                // getOrDefault 在键不存在时返回默认值，避免 null。
                candidate = query.getOrDefault("token", "");
            }
            // 校验令牌：是否与当前服务器持有的令牌完全一致（采用恒定时间比较）。
            if (!qr.validate(candidate)) {
                log("二维码登录失败：令牌无效 @" + ip);
                sendError(401, "二维码已失效，请在电脑管理控制台刷新后重新扫描");
                return;
            }
            // 访客名由固定前缀 + IP 后 4 位组成，便于在管理界面区分不同扫码设备。
            String guestName = "访客-" + guestSuffix(ip);
            // 创建访客会话：角色 guest，最后一个参数 true 表示 guest。
            String newToken = auth.sessions.create(guestName, "guest", ip, true);
            devices.attachUser(ip, guestName, "guest", true);
            log("二维码登录成功：" + guestName + " @" + ip);
            // 手动组装访客用户信息：访客没有账号记录，也不允许修改密码。
            Map<String, Object> user = new LinkedHashMap<>();
            user.put("username", guestName);
            user.put("role", "guest");
            user.put("must_change_password", false);
            user.put("guest", true);
            sendJson(200, Json.obj("ok", true, "token", newToken, "user", user));
        }

        /**
         * 处理 {@code POST /api/auth/change-password}：修改当前登录用户的密码。
         * <p>
         * 必须先登录，且扫码访客不允许修改密码（访客没有持久化账号）。
         * 旧密码由 {@code auth.accounts.changePassword} 再次校验，防止会话被盗后直接改密。
         *
         * @throws IOException 读取请求体或写响应失败
         */
        private void handleChangePassword() throws IOException {
            // 修改密码属于写操作，只接受 POST。
            if (!"POST".equals(method)) {
                sendError(405, "请使用 POST");
                return;
            }
            // 重新解析令牌：本接口可能被独立调用，不能假设 run() 已经设置过 session。
            session = currentSession();
            // 令牌缺失或已失效：401。
            if (session == null) {
                sendError(401, "请先登录");
                return;
            }
            // guest 会话没有账号记录，修改密码没有意义，也避免越权。
            if (session.guest) {
                sendError(403, "扫码访客无需也不能修改密码");
                return;
            }
            Map<String, Object> req = readJsonBody();
            String oldPwd = Json.getString(req, "old_password", "");
            String newPwd = Json.getString(req, "new_password", "");
            // 长度使用 Auth 中定义的常量，保证前后端规则一致（当前为 8~64）。
            // || 是短路或：左边成立时不再计算右边。
            if (newPwd.length() < Auth.PASSWORD_MIN_LEN
                    || newPwd.length() > Auth.PASSWORD_MAX_LEN) {
                sendError(400, "新密码长度需在 8~64 位之间");
                return;
            }
            // 返回 null 表示成功；否则返回可直接展示给用户的中文错误信息。
            String error = auth.accounts.changePassword(session.username, oldPwd, newPwd);
            // 返回非 null 表示旧密码错误或新密码不符合规则，把原因原样告诉用户。
            if (error != null) {
                sendError(400, error);
                return;
            }
            log("密码修改成功：" + session.username + " @" + ip);
            sendJson(200, Json.obj("ok", true, "message", "密码修改成功"));
        }

        /**
         * 处理 {@code POST /api/auth/logout}：退出登录。
         * <p>
         * 即使令牌无效也返回成功（幂等），避免前端因重复退出而卡在错误页。
         * 令牌有效时同时解除设备与用户的绑定。
         *
         * @throws IOException 写响应失败
         */
        private void handleLogout() throws IOException {
            // 退出登录会改变服务端状态，只接受 POST，避免被链接预取误触发。
            if (!"POST".equals(method)) {
                sendError(405, "请使用 POST");
                return;
            }
            // 先取出令牌字符串（可能来自 Authorization 头或 ?token=）。
            String t = bearerOrQueryToken();
            // 先查出会话，用于稍后解除设备绑定；令牌无效时 s 为 null。
            Auth.Session s = auth.sessions.validate(t);
            // 吊销令牌：从会话表中删除，之后再用这个令牌请求都会 401。
            auth.sessions.revoke(t);
            // 只有令牌原本有效时才需要解除设备与用户的绑定。
            if (s != null) {
                devices.clearUser(ip, s.username);
            }
            sendJson(200, Json.obj("ok", true));
        }

        /**
         * 处理 {@code /api/auth/me}：返回当前登录用户信息，供前端刷新页面时恢复登录态。
         * <p>
         * 访客直接返回固定的访客信息；普通用户从账号库读取最新资料
         * （这样修改密码、角色变化后能及时反映）。
         *
         * @throws IOException 写响应失败
         */
        private void handleMe() throws IOException {
            session = currentSession();
            // 没有有效令牌：返回 401，让前端回到登录页。
            if (session == null) {
                sendError(401, "未登录");
                return;
            }
            // 访客没有账号记录，构造一个与登录时一致的响应结构。
            if (session.guest) {
                sendJson(200, Json.obj(
                        "ok", true,
                        "username", session.username,
                        "role", "guest",
                        "must_change_password", false,
                        "guest", true));
                return;
            }
            // 普通用户：按用户名查询账号信息。若账号已被管理员删除，则吊销当前令牌。
            Map<String, Object> acct = auth.accounts.getUser(session.username);
            // 账号已被删除：吊销当前令牌，要求重新登录。
            if (acct == null) {
                auth.sessions.revoke(token);
                sendError(401, "账户不存在，请重新登录");
                return;
            }
            // 在账户信息上补充前端需要的字段后整体返回。
            acct.put("ok", true);
            acct.put("guest", false);
            sendJson(200, acct);
        }

        // --------------------------------------------------------------
        // 服务时长 / 设备状态
        // --------------------------------------------------------------

        /**
         * 处理 {@code GET /api/usage}：返回本次服务已运行时长与累计运行时长。
         * <p>
         * {@code formatDuration} 返回长度为 2 的字符串数组：下标 0 是 "HH:MM:SS" 形式，
         * 下标 1 是“共 x 年 x 月 x 日”形式的中文描述。
         *
         * @throws IOException 写响应失败
         */
        private void handleUsage() throws IOException {
            String[] s = Auth.formatDuration(usage.sessionSeconds());
            String[] t = Auth.formatDuration(usage.totalSeconds());
            sendJson(200, Json.obj(
                    "ok", true,
                    "session", s[0], "session_cal", s[1],
                    "total", t[0], "total_cal", t[1]));
        }

        /**
         * 处理 {@code GET /api/device/me}：返回当前设备的状态快照。
         * <p>
         * 前端定时轮询该接口：若状态变为 PAUSED/DISABLED，可以立即提示或跳转。
         * 如果请求带了有效令牌，会顺便刷新设备与用户的绑定关系。
         *
         * @throws IOException 写响应失败
         */
        private void handleDeviceMe() throws IOException {
            // 该接口允许未登录访问，因此 session 可能为 null，不能直接使用。
            session = currentSession();
            // 有有效会话时顺便刷新设备上的用户信息。
            if (session != null) {
                devices.attachUser(ip, session.username, session.role, session.guest);
            }
            // snapshot 返回设备信息（IP、状态、流量、最后活跃时间等）的副本，
            // 修改这个 Map 不会影响 Devices 内部数据。
            Map<String, Object> out = device.snapshot();
            out.put("ok", true);
            out.put("qr_enabled", qr.enabled());
            sendJson(200, out);
        }

        // --------------------------------------------------------------
        // 文件 API
        // --------------------------------------------------------------

        /**
         * 处理 {@code GET /api/list}：列出某个共享根下的一级目录内容。
         * <p>
         * 查询参数：{@code root} 共享根下标（默认 0），{@code path} 相对路径（默认根目录）。
         * 只列一层，不递归；子目录由前端再次请求展开。
         *
         * @throws IOException 写响应失败
         */
        private void handleList() throws IOException {
            // 目录列表是只读操作，只允许 GET/HEAD。
            if (!isReadMethod()) {
                sendError(405, "请使用 GET");
                return;
            }
            // 解析 root 参数：非法或越界时回退到 0 号根目录。
            int rootIdx = parseRootIndex();
            Path root = rootAt(rootIdx);
            // path 缺省为空串，表示共享根本身。
            String rel = query.getOrDefault("path", "");
            // safeJoin 会做归一化、目录穿越检查与符号链接检查；返回 null 表示不允许访问。
            Path dir = safeJoin(root, rel);
            // safeJoin 返回 null 表示路径非法或越界；目标不是目录也按“目录不存在”处理。
            if (dir == null || !Files.isDirectory(dir)) {
                sendError(404, "目录不存在");
                return;
            }
            // buildListing 读取目录条目并组装成 JSON 结构。
            sendJson(200, buildListing(root, rootIdx, rel, dir));
        }

        /**
         * 处理 {@code GET /api/search?q=关键字}：在所有共享根中按文件名搜索。
         * <p>
         * 结果上限为 {@link Server#SEARCH_LIMIT}，并带有时间与扫描数量上限，
         * 防止一次搜索长时间占用线程。返回的 {@code truncated} 告诉前端结果是否被截断。
         *
         * @throws IOException 写响应失败
         */
        private void handleSearch() throws IOException {
            // 搜索是只读操作，只允许 GET/HEAD。
            if (!isReadMethod()) {
                sendError(405, "请使用 GET");
                return;
            }
            // 关键字去首尾空白；空关键字直接返回空结果，避免无意义地扫描整个磁盘。
            String keyword = query.getOrDefault("q", "").trim();
            List<Object> results = new ArrayList<>();
            // 空关键字不扫描磁盘，直接返回空结果，避免无谓的 IO。
            if (!keyword.isEmpty()) {
                // for 循环遍历所有共享根。循环条件同时检查“还有根”和“结果未达上限”：
                // 一旦收满 200 条就提前结束，不再扫描后面的根。
                for (int i = 0; i < config.roots.size() && results.size() < SEARCH_LIMIT; i++) {
                    Path root = config.roots.get(i);
                    // 每个根最多再找“剩余名额”条，避免一个根就占满全部结果。
                    // results.addAll 把子列表中的元素一次性追加到总结果。
                    results.addAll(searchRoot(root, i, keyword,
                            SEARCH_LIMIT - results.size()));
                }
            }
            sendJson(200, Json.obj(
                    "ok", true, "query", keyword, "results", results,
                    "truncated", results.size() >= SEARCH_LIMIT));
        }

        /**
         * 处理 {@code GET /api/info}：返回服务器名称、版本、主机名、端口、共享根列表与运行时长。
         * <p>
         * 前端“关于/服务器信息”面板使用该接口。逐个共享根返回可用空间，便于用户选择存储位置。
         *
         * @throws IOException 写响应失败
         */
        private void handleInfo() throws IOException {
            // 服务器信息查询是只读操作，只允许 GET/HEAD。
            if (!isReadMethod()) {
                sendError(405, "请使用 GET");
                return;
            }
            List<Object> roots = new ArrayList<>();
            // 遍历配置中的所有共享根。size() 每次循环都会重新读取，
            // 这里 config.roots 是只读列表，因此没有并发修改问题。
            for (int i = 0; i < config.roots.size(); i++) {
                Path r = config.roots.get(i);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("index", i);
                item.put("path", r.toString());
                // getFileName() 对根路径（如 C:\）可能返回 null，此时退回完整路径字符串。
                item.put("name", r.getFileName() == null ? r.toString()
                        : r.getFileName().toString());
                item.put("free", freeSpace(r));
                roots.add(item);
            }
            String host;
            try {
                // InetAddress.getLocalHost() 查询本机主机名；某些网络环境下可能很慢或失败。
                host = InetAddress.getLocalHost().getHostName();
            } catch (Exception e) {
                // 获取失败不影响接口，给一个占位值。
                host = "unknown";
            }
            sendJson(200, Json.obj(
                    "ok", true,
                    "name", "Local File Server (Java)",
                    "version", Config.VERSION,
                    "host", host,
                    "port", actualPort,
                    "roots", roots,
                    "qr_enabled", qr.enabled(),
                    // 毫秒差除以 1000.0 得到秒，并保留小数；使用 1000.0 而非 1000 是为了避免整数除法。
                    "uptime", (System.currentTimeMillis() - startedAt) / 1000.0));
        }

        /**
         * 处理 {@code /files/{root}/{rel}}：下载、预览文件，或浏览子目录。
         * <p>
         * URL 结构示例：{@code /files/0/docs/a.pdf}，其中 0 是共享根下标，
         * {@code docs/a.pdf} 是相对该根的路径。
         * <p>
         * 特别处理：
         * <ul>
         *   <li>路径不安全（包含 ../ 或指向根外）：403。</li>
         *   <li>目标是目录：返回 JSON 目录列表，而不是文件内容。</li>
         *   <li>带 {@code thumb} 参数且是图片：返回 JPEG 缩略图。</li>
         *   <li>其他情况：交给 serveFile 输出文件，支持 Range 断点与限速。</li>
         * </ul>
         *
         * @param path 完整请求路径，必须以 "/files/" 开头
         * @throws IOException 输出文件或写响应失败
         */
        private void handleFile(String path) throws IOException {
            // 文件下载/预览只允许只读方法，防止用 POST 触发副作用。
            if (!isReadMethod()) {
                sendError(405, "请使用 GET");
                return;
            }
            // substring 从指定下标截到末尾，去掉前缀 "/files/"。
            String rest = path.substring("/files/".length());
            // indexOf 返回第一个 '/' 的位置；-1 表示没有斜杠（只给了根下标）。
            int slash = rest.indexOf('/');
            int rootIdx;
            String rel;
            // 没有斜杠：URL 只给了共享根下标，没有具体文件。
            if (slash < 0) {
                // 形如 "/files/0"：只有根下标，相对路径为空（根目录本身）。
                rootIdx = parseInt(rest, 0);
                rel = "";
            } else {
                // 形如 "/files/0/a/b.txt"：斜杠前是下标，斜杠后是相对路径。
                rootIdx = parseInt(rest.substring(0, slash), 0);
                rel = rest.substring(slash + 1);
            }
            // 下标必须落在合法范围内，否则 400（请求参数错误）。
            if (rootIdx < 0 || rootIdx >= config.roots.size()) {
                sendError(400, "无效的共享根");
                return;
            }
            Path root = config.roots.get(rootIdx);
            // 关键安全步骤：把所有相对路径统一交给 safeJoin 校验。
            Path target = safeJoin(root, rel);
            // 返回 null 表示路径越界、包含非法片段或解析失败：403 拒绝。
            if (target == null) {
                sendError(403, "路径被拒绝");
                return;
            }
            // 路径安全但目标不存在：404。
            if (!Files.exists(target)) {
                sendError(404, "文件不存在");
                return;
            }
            // 目录请求返回 JSON 列表，前端据此渲染文件网格。
            if (Files.isDirectory(target)) {
                sendJson(200, buildListing(root, rootIdx, rel, target));
                return;
            }

            // containsKey 只判断参数是否存在，不关心值；?thumb=1 与 ?thumb= 都会进入。
            if (query.containsKey("thumb")) {
                byte[] thumb = thumbnail(target);
                // 只有成功生成缩略图才返回它；否则继续走原图流程。
                if (thumb != null) {
                    // 缩略图允许浏览器缓存 1 天（86400 秒），减少重复生成。
                    sendBytes(200, "image/jpeg", thumb, "public, max-age=86400");
                    return;
                }
                // 生成失败（非图片、解码失败、缩略图关闭）时继续走原文件下载。
            }
            // 原文件缓存 1 小时；serveFile 内部会处理 ETag 与 Range。
            serveFile(target, "public, max-age=3600");
        }

        // --------------------------------------------------------------
        // 静态页面
        // --------------------------------------------------------------

        /**
         * 返回前端静态文件（登录页、CSS、JS）。
         * <p>
         * 路由规则："/" 与 "/index.html" 映射到 web/index.html；
         * "/static/xxx" 映射到 web/xxx。index.html 使用 no-cache，
         * 保证前端更新后用户能立即拿到新页面；其余静态资源缓存 1 小时。
         *
         * @param path 已确认属于页面或 /static/ 的请求路径
         * @throws IOException 读取文件或写响应失败
         */
        private void serveStatic(String path) throws IOException {
            // 静态资源同样只允许只读方法。
            if (!isReadMethod()) {
                sendError(405, "请使用 GET");
                return;
            }
            // webDir 未配置或目录不存在时，属于服务器配置问题，返回 500。
            if (config.webDir == null || !Files.isDirectory(config.webDir)) {
                sendError(500, "web 目录不存在");
                return;
            }
            String rel;
            String cache;
            // 根路径与 /index.html 都映射到首页；其余按 /static/ 前缀取相对路径。
            if (path.equals("/") || path.equals("/index.html")) {
                rel = "index.html";
                // no-cache 不是“不缓存”，而是“每次使用前都要向服务器确认”，
                // 这样 HTML 更新后不会继续引用旧的 JS/CSS。
                cache = "no-cache";
            } else {
                // 去掉 "/static/" 前缀，得到 web 目录内的相对路径。
                rel = path.substring("/static/".length());
                cache = "public, max-age=3600";
            }
            // 同样使用 safeJoin，防止 /static/../ 读取 web 目录之外的文件。
            Path target = safeJoin(config.webDir, rel);
            // isRegularFile 排除目录、设备文件等，只允许真正的普通文件。
            if (target == null || !Files.isRegularFile(target)) {
                sendError(404, "资源不存在");
                return;
            }
            serveFile(target, cache);
        }

        // --------------------------------------------------------------
        // 响应辅助
        // --------------------------------------------------------------

        /**
         * 拒绝被禁用设备的请求。
         * <p>
         * 根据请求类型返回不同格式：API 请求返回 JSON，页面请求返回一段内嵌样式的 HTML。
         * 这样无论浏览器直接访问页面还是前端调用接口，都能得到可理解的提示。
         *
         * @param path 请求路径，用于区分 /api/ 与普通页面
         * @throws IOException 写响应失败
         */
        private void denyDisabled(String path) throws IOException {
            String message = "此设备已被管理员禁用，请在管理控制台恢复后再访问。";
            // API 调用返回 JSON；页面访问返回 HTML，按客户端类型选择响应格式。
            if (path.startsWith("/api/")) {
                // 接口调用方（前端 JS）按 JSON 解析，返回 JSON 更合适。
                sendJson(403, Json.obj("ok", false, "error", message,
                        "state", "DISABLED"));
            } else {
                // 页面访问返回完整 HTML，用户能直接看到原因。
                // 字符串中的 \" 是转义的双引号；+ 用于拼接多行字符串常量。
                byte[] html = ("<!doctype html><html lang=\"zh-CN\"><meta charset=\"utf-8\">"
                        + "<title>设备已禁用</title><body style=\"background:#0f172a;color:#e2e8f0;"
                        + "font-family:system-ui;display:flex;align-items:center;justify-content:center;"
                        + "height:100vh;margin:0\"><div style=\"text-align:center\">"
                        + "<div style=\"font-size:52px;font-weight:700\">403</div>"
                        + "<h2>设备已被管理员禁用</h2>"
                        + "<p style=\"color:#94a3b8\">" + message + "</p></div></body></html>")
                        // String 是 Unicode 字符序列，写入网络前必须编码成字节；
                        // 明确使用 UTF-8，避免中文在浏览器中乱码。
                        .getBytes(StandardCharsets.UTF_8);
                sendBytes(403, "text/html; charset=utf-8", html, "no-store");
            }
        }

        /**
         * 发送 JSON 响应。
         *
         * @param status HTTP 状态码，例如 200、400、404、500
         * @param obj    要序列化的对象（通常是 Json.obj 生成的 Map）
         * @throws IOException 写响应失败
         */
        private void sendJson(int status, Map<String, Object> obj) throws IOException {
            // 先序列化成 JSON 文本，再按 UTF-8 转成字节数组。
            byte[] bytes = Json.stringify(obj).getBytes(StandardCharsets.UTF_8);
            // no-store：禁止浏览器和中间代理缓存接口响应，避免状态过期或泄露。
            sendBytes(status, "application/json; charset=utf-8", bytes, "no-store");
        }

        /**
         * 发送统一格式的错误 JSON：{@code {"ok":false,"error":"..."}}。
         *
         * @param status  HTTP 状态码
         * @param message 面向用户的中文错误信息
         * @throws IOException 写响应失败
         */
        private void sendError(int status, String message) throws IOException {
            sendJson(status, Json.obj("ok", false, "error", message));
        }

        /**
         * 所有字节型响应的统一出口：设置响应头、发送状态行，再写响应体。
         * <p>
         * HEAD 请求的特殊处理：HEAD 与 GET 的响应头完全相同，但不发送响应体。
         * 因此这里手动设置 Content-Length，并给 sendResponseHeaders 传 -1（表示无响应体）。
         * <p>
         * sendResponseHeaders 的第二个参数含义：大于 0 表示固定长度的响应体；
         * 0 表示 chunked（分块传输）；-1 表示没有响应体。
         *
         * @param status       HTTP 状态码
         * @param contentType  Content-Type 头
         * @param bytes        响应体字节；HEAD 时只使用它的长度
         * @param cacheControl Cache-Control 头，null 时使用 no-store
         * @throws IOException 写响应失败
         */
        private void sendBytes(int status, String contentType, byte[] bytes,
                               String cacheControl) throws IOException {
            // 一个请求只能响应一次；responded 防止重复调用导致协议错误。
            if (responded) {
                return;
            }
            responded = true;
            // getResponseHeaders 返回可修改的响应头集合，set 会覆盖同名头。
            Headers headers = ex.getResponseHeaders();
            headers.set("Content-Type", contentType);
            headers.set("Cache-Control", cacheControl == null ? "no-store" : cacheControl);
            // nosniff 阻止浏览器“猜”内容类型，降低把文本当脚本执行的风险。
            headers.set("X-Content-Type-Options", "nosniff");
            // 不发送 Referer，减少从本站跳转时泄露路径信息。
            headers.set("Referrer-Policy", "no-referrer");
            // 自定义头，方便调试时确认设备状态。
            headers.set("X-Device-State", device.state.name());
            // HEAD 请求只发送响应头，不发送响应体。
            if (head) {
                // HEAD：必须告诉客户端“如果这是 GET 会有多长”，但不写 body。
                headers.set("Content-Length", String.valueOf(bytes.length));
                ex.sendResponseHeaders(status, -1);
            } else {
                // 长度为 0 时传 -1，表示没有响应体；否则传实际长度。
                ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
                // 有内容才写响应体；空数组不需要 write。
                if (bytes.length > 0) {
                    // write(byte[]) 一次写出整个数组；flush 确保数据立即推送。
                    body.write(bytes);
                    body.flush();
                }
            }
        }

        // --------------------------------------------------------------
        // 文件流（Range / 限速 / 缓存）
        // --------------------------------------------------------------

        /**
         * 输出一个文件，支持条件请求（ETag）、断点续传（Range）与带宽限制。
         * <p>
         * HTTP 要点：
         * <ul>
         *   <li>200：完整文件；206：只返回请求的那一段（Partial Content）。</li>
         *   <li>304：客户端缓存仍然有效（If-None-Match 命中），不需要重传。</li>
         *   <li>416：Range 不合法，用 {@code Content-Range: bytes *}{@code /总长} 告知实际大小。</li>
         *   <li>Content-Range 格式：{@code bytes 起始-结束/总长度}。</li>
         * </ul>
         * <p>
         * 大文件不会一次性读入内存，而是按 {@link Server#CHUNK_SIZE} 一块块写入响应，
         * 因此内存占用与文件大小无关。限速通过每块写完后的 sleep 实现。
         *
         * @param path         要发送的文件路径，调用方已确认存在且不是目录
         * @param cacheControl Cache-Control 头值
         * @throws IOException 读取文件或写响应失败（客户端断开时也会抛出）
         */
        private void serveFile(Path path, String cacheControl) throws IOException {
            BasicFileAttributes attrs;
            try {
                // BasicFileAttributes 是一次性读取到的文件元数据快照：大小、修改时间、是否目录等。
                attrs = Files.readAttributes(path, BasicFileAttributes.class);
            } catch (IOException e) {
                // 文件在“检查存在”之后、读取之前被删除，也会走到这里。
                sendError(404, "文件不存在");
                return;
            }
            long size = attrs.size();
            String ctype = contentType(path);
            String etag = etag(path, attrs);

            // If-None-Match 是浏览器的条件请求：它带着上次收到的 ETag 来问“变了没有”。
            String inm = ex.getRequestHeaders().getFirst("If-None-Match");
            // 客户端带条件请求且 ETag 命中：内容没变，返回 304 让浏览器用缓存。
            if (inm != null && etagMatches(inm, etag)) {
                responded = true;
                Headers h = ex.getResponseHeaders();
                h.set("ETag", etag);
                h.set("Cache-Control", cacheControl == null ? "no-store" : cacheControl);
                // 304 不能有响应体，因此长度参数为 -1。
                ex.sendResponseHeaders(304, -1);
                return;
            }

            // 默认返回整个文件：区间是 [0, size-1]，状态 200。
            long start = 0;
            long end = size - 1;
            int status = 200;
            String range = ex.getRequestHeaders().getFirst("Range");
            // 有合法的 Range 头就按区间响应（断点续传/视频拖动）。
            if (range != null && range.startsWith("bytes=")) {
                // 解析形如 "bytes=0-1023" 或 "bytes=1000-" 的请求。
                long[] parsed = parseRange(range, size);
                // 解析失败或区间越界：416，并告知文件真实大小。
                if (parsed == null) {
                    // 区间非法（超出文件、start > end 等）：416 Range Not Satisfiable。
                    // "bytes */size" 告诉客户端文件的真实总长度。
                    responded = true;
                    ex.getResponseHeaders().set("Content-Range", "bytes */" + size);
                    ex.sendResponseHeaders(416, -1);
                    return;
                }
                start = parsed[0];
                end = parsed[1];
                status = 206;
            }
            // 本次要发送的字节数。空文件时 end = -1，直接按 0 处理。
            long length = size == 0 ? 0 : end - start + 1;

            responded = true;
            Headers headers = ex.getResponseHeaders();
            headers.set("Content-Type", ctype);
            // 告诉客户端“本资源支持按字节范围请求”，播放器据此实现拖动进度条。
            headers.set("Accept-Ranges", "bytes");
            headers.set("ETag", etag);
            headers.set("Cache-Control", cacheControl == null ? "no-store" : cacheControl);
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("X-Device-State", device.state.name());
            // 206 Partial Content 必须带 Content-Range，说明返回的是哪一段。
            if (status == 206) {
                headers.set("Content-Range", "bytes " + start + "-" + end + "/" + size);
            }
            // 媒体类型允许跨域加载，方便前端 <video>/<audio> 直接引用。
            if (ctype.startsWith("audio/") || ctype.startsWith("video/")) {
                headers.set("Access-Control-Allow-Origin", "*");
            }
            // ?download=1 表示强制下载而非内联预览。
            if ("1".equals(query.get("download"))) {
                // URLEncoder 会把空格编码成 '+'，但 RFC 5987 的文件名要求 %20，所以替换。
                // filename*=UTF-8'' 是 RFC 5987 规定的“带字符集的文件名”写法，支持中文名。
                String encoded = URLEncoder.encode(path.getFileName().toString(),
                        StandardCharsets.UTF_8).replace("+", "%20");
                headers.set("Content-Disposition", "attachment; filename*=UTF-8''" + encoded);
            }

            // HEAD 请求：只发送响应头，不写响应体，但仍要给出 Content-Length。
            if (head) {
                headers.set("Content-Length", String.valueOf(length));
                ex.sendResponseHeaders(status, -1);
                return;
            }
            // 正常响应：告诉 HttpServer 本次响应体的精确长度。
            ex.sendResponseHeaders(status, length == 0 ? -1 : length);
            // 空文件没有响应体，直接结束。
            if (length == 0) {
                // 空文件不需要写任何字节。
                return;
            }

            int kbps = config.maxBandwidthKbps;
            // 限速计算：每发送 CHUNK_SIZE 字节应等待多少秒。
            // 配置项单位是 KB/s（见 Config.maxBandwidthKbps），乘以 1024.0 换算成字节/秒；
            // 用 1024.0 而不是 1024，是为了强制进行浮点除法，避免整数除法把延迟算成 0。
            double delaySeconds = kbps > 0
                    ? CHUNK_SIZE / (kbps * 1024.0) : 0;
            // try-with-resources：无论正常结束还是抛异常，都会自动调用 raf.close()。
            // RandomAccessFile 支持 seek，可以从文件中任意位置开始读，正好用于 Range。
            try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
                // 把文件指针移动到本次响应的起始字节。
                raf.seek(start);
                byte[] buf = new byte[CHUNK_SIZE];
                long remaining = length;
                // 循环发送，直到剩余字节为 0。终止条件明确：remaining 递减。
                while (remaining > 0) {
                    // 最后一次可能不足一块，取 min 避免多读。
                    // Math.min 返回 int 或 long，这里两个参数都是 int，结果是 int。
                    int want = (int) Math.min(buf.length, remaining);
                    // read 返回实际读到的字节数；文件被截断时可能小于 want。
                    int read = raf.read(buf, 0, want);
                    // -1 表示文件结束；0 表示本次没读到数据。两种情况都停止循环。
                    if (read <= 0) {
                        // -1 表示到达文件末尾；0 表示本次没有读到数据，继续循环可能死循环，因此退出。
                        break;
                    }
                    // write(byte[], offset, length) 只写出缓冲区中有效的 read 个字节。
                    body.write(buf, 0, read);
                    remaining -= read;
                    // 只有配置了限速（kbps > 0）才需要睡眠等待。
                    if (delaySeconds > 0) {
                        try {
                            // 睡眠实现限速。Thread.sleep 可能被 interrupt 打断。
                            Thread.sleep((long) (delaySeconds * 1000));
                        } catch (InterruptedException e) {
                            // 恢复中断标志，让上层（例如 stop 时的 shutdownNow）知道线程被中断；
                            // 然后直接返回，停止本次传输。
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                // 把缓冲区中剩余数据全部推给客户端。
                body.flush();
            }
        }

        // --------------------------------------------------------------
        // 目录 / 搜索 / 缩略图
        // --------------------------------------------------------------

        /**
         * 读取目录的第一层内容并组装成前端需要的 JSON 结构。
         * <p>
         * 每个条目包含：name（文件名）、type（dir/file）、size（目录为 0）、
         * mtime（秒级时间戳）、ext（小写扩展名）、preview（是否可预览）、children（固定 null）。
         * 目录排在文件前面，同类按名称不区分大小写排序。
         *
         * @param root    共享根路径；预留给调用方，当前方法体未直接使用
         * @param rootIdx 共享根下标，原样返回给前端
         * @param rel     当前目录相对共享根的路径
         * @param dir     当前目录的真实路径
         * @return JSON 结构的 Map；读取失败时返回带 ok=false 的 Map
         */
        private Map<String, Object> buildListing(Path root, int rootIdx,
                                                 String rel, Path dir) {
            List<Map<String, Object>> entries = new ArrayList<>();
            // try-with-resources：DirectoryStream 表示“已打开的目录句柄”，用完必须关闭。
            // var 是 Java 10 的局部变量类型推断，编译器根据右边推断出 DirectoryStream<Path>。
            try (var stream = Files.newDirectoryStream(dir)) {
                // 增强 for 循环：DirectoryStream 实现了 Iterable<Path>，逐个遍历目录项。
                // 只遍历一层，不进入子目录。
                for (Path p : stream) {
                    String name = p.getFileName().toString();
                    // 配置中的隐藏文件规则（如以 . 开头、或用户自定义名称）直接跳过。
                    if (config.isHidden(name)) {
                        continue;
                    }
                    try {
                        BasicFileAttributes attr = Files.readAttributes(
                                p, BasicFileAttributes.class);
                        // LinkedHashMap 保持插入顺序，最终 JSON 字段顺序与这里一致。
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("name", name);
                        item.put("type", attr.isDirectory() ? "dir" : "file");
                        // 目录本身没有有意义的“文件大小”，统一给 0。
                        item.put("size", attr.isDirectory() ? 0 : attr.size());
                        // FileTime.toMillis 得到毫秒，除以 1000 得到秒级时间戳（整数除法会截断）。
                        item.put("mtime", attr.lastModifiedTime().toMillis() / 1000);
                        // 文件才计算扩展名与可预览标记；目录走 else 分支。
                        if (!attr.isDirectory()) {
                            String ext = extension(name);
                            item.put("ext", ext);
                            // Set.contains 判断扩展名是否在可预览集合中，结果是 boolean。
                            item.put("preview", PREVIEWABLE.contains(ext));
                        } else {
                            // 目录没有扩展名，也不能直接预览。
                            item.put("ext", "");
                            item.put("preview", false);
                        }
                        // 保留字段：本接口不递归返回子节点，前端需要时再请求。
                        item.put("children", null);
                        entries.add(item);
                    } catch (IOException ignored) {
                        // 单个文件无权限时跳过
                    }
                }
            } catch (IOException e) {
                // 整个目录打不开（例如权限不足）：返回错误对象，调用方会原样序列化。
                return new LinkedHashMap<>(Json.obj("ok", false,
                        "error", "权限不足，无法读取目录"));
            }
            // 排序：目录优先，然后按名称小写字典序。
            // Comparator.comparing 接收一个“提取排序键”的函数（lambda）；
            // !"dir".equals(...) 把“是目录”映射为 false，false 排在 true 前面，
            // 因此目录排在文件前面。thenComparing 表示第一关键字相同时再比较名称。
            entries.sort(Comparator
                    .comparing((Map<String, Object> m) -> !"dir".equals(m.get("type")))
                    .thenComparing(m -> String.valueOf(m.get("name")).toLowerCase(Locale.ROOT)));

            String normalized = normalizeRel(rel);
            String parent = null;
            // 非根目录才需要计算“上一级”路径；根目录没有父级。
            if (!normalized.isEmpty()) {
                // Path.of 把字符串转成 Path；getParent 返回上一级，根目录时返回 null。
                Path parentPath = Path.of(normalized).getParent();
                // 统一用 '/' 作为 URL 中的分隔符，Windows 的 '\' 需要替换。
                parent = parentPath == null ? null
                        : parentPath.toString().replace('\\', '/');
            }
            // Json.obj 是可变参数方法：key1, value1, key2, value2... 依次放入 Map。
            return Json.obj(
                    "ok", true,
                    "root", rootIdx,
                    "path", dir.toString(),
                    "rel", normalized,
                    "parent", parent,
                    "entries", entries);
        }

        /**
         * 在单个共享根中递归搜索文件名包含关键字的条目（目录和文件都算）。
         * <p>
         * 使用 NIO 的 {@code Files.walkFileTree} + {@code SimpleFileVisitor} 实现目录树遍历：
         * 访问者模式，遍历过程中每遇到目录/文件就回调对应方法，由返回值决定继续、跳过还是终止。
         * <p>
         * 三重上限保证请求不会失控：结果数达到 limit、扫描条目数达到
         * {@link Server#SEARCH_MAX_SCANNED}、或耗时超过 {@link Server#SEARCH_MAX_MS}。
         *
         * @param root    要搜索的共享根
         * @param rootIdx 共享根下标，写入每条结果
         * @param keyword 关键字（调用方已 trim，非空）
         * @param limit   本次最多返回多少条
         * @return 结果列表；无权限的子树会被跳过，异常时返回已找到的部分结果
         */
        private List<Object> searchRoot(Path root, int rootIdx, String keyword, int limit) {
            List<Object> results = new ArrayList<>();
            // 名额已用完（或调用方传了负数）：不必遍历，直接返回空列表。
            // 名额已用完时直接返回空列表，避免无意义的遍历。
            if (limit <= 0) {
                return results;
            }
            // 统一转小写做“不区分大小写”的包含匹配。
            String kw = keyword.toLowerCase(Locale.ROOT);
            // 截止时间 = 当前时间 + 10 秒；循环中不断比较，超过就终止。
            long deadline = System.currentTimeMillis() + SEARCH_MAX_MS;
            // 用一个长度为 1 的 int 数组当“可变计数器”。
            // 原因：lambda/匿名类只能捕获 effectively final 的局部变量，
            // 普通 int 不能修改；而数组引用不变、元素可改，从而绕过这一限制。
            int[] scanned = {0};
            try {
                // 参数说明：
                // root：起点；
                // EnumSet.noneOf(FileVisitOption.class)：不启用任何遍历选项（默认不跟随符号链接）；
                // Integer.MAX_VALUE：最大递归深度不限；
                // new SimpleFileVisitor<>() {...}：匿名子类，只覆盖我们关心的回调。
                // 泛型 <> 由编译器推断为 <Path>。
                Files.walkFileTree(root, EnumSet.noneOf(FileVisitOption.class),
                        Integer.MAX_VALUE, new SimpleFileVisitor<>() {
                            /**
                             * 进入一个目录之前调用（包括根目录本身）。
                             * 返回 SKIP_SUBTREE 表示不进入该目录，CONTINUE 表示继续遍历。
                             */
                            @Override
                            public FileVisitResult preVisitDirectory(Path dir,
                                                                     BasicFileAttributes attrs) {
                                // 根目录本身不参与“名称匹配”，但仍要遍历它的内容。
                                if (!dir.equals(root)) {
                                    String name = dir.getFileName().toString();
                                    // 隐藏目录：整个子树跳过，既省时间也避免暴露隐藏内容。
                                    if (config.isHidden(name)) {
                                        return FileVisitResult.SKIP_SUBTREE;
                                    }
                                    scanned[0]++;
                                    // 目录名命中关键字就加入结果；contains 判断子串，
                                    // 两边都转小写实现忽略大小写。
                                    if (name.toLowerCase(Locale.ROOT).contains(kw)) {
                                        results.add(resultItem(root, rootIdx, dir));
                                    }
                                }
                                // 任意一个上限达到就 TERMINATE：立即结束整棵树的遍历。
                                if (results.size() >= limit
                                        || scanned[0] >= SEARCH_MAX_SCANNED
                                        || System.currentTimeMillis() > deadline) {
                                    return FileVisitResult.TERMINATE;
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            /**
                             * 每访问到一个普通文件时调用。
                             * 返回 CONTINUE 继续遍历，TERMINATE 结束遍历。
                             */
                            @Override
                            public FileVisitResult visitFile(Path file,
                                                             BasicFileAttributes attrs) {
                                String name = file.getFileName().toString();
                                // 隐藏文件：跳过，但继续遍历其他文件。
                                if (config.isHidden(name)) {
                                    return FileVisitResult.CONTINUE;
                                }
                                scanned[0]++;
                                // 文件名命中关键字就加入结果。
                                if (name.toLowerCase(Locale.ROOT).contains(kw)) {
                                    results.add(resultItem(root, rootIdx, file));
                                }
                                // 任一上限达到就终止遍历：结果已满、扫描过多或已超时。
                                if (results.size() >= limit
                                        || scanned[0] >= SEARCH_MAX_SCANNED
                                        || System.currentTimeMillis() > deadline) {
                                    return FileVisitResult.TERMINATE;
                                }
                                return FileVisitResult.CONTINUE;
                            }

                            /**
                             * 访问某个文件/目录失败时调用（例如没有权限、文件被删除）。
                             * 这里选择忽略错误继续遍历，保证一个坏目录不会让整个搜索失败。
                             */
                            @Override
                            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                                return FileVisitResult.CONTINUE;
                            }
                        });
            } catch (IOException ignored) {
                // 返回已找到的部分结果
            }
            return results;
        }

        /**
         * 构造一条搜索结果：共享根下标、根的绝对路径、相对根的路径。
         *
         * @param root    共享根
         * @param rootIdx 共享根下标
         * @param p       命中的目录或文件
         * @return 可直接序列化为 JSON 的 Map
         */
        private Map<String, Object> resultItem(Path root, int rootIdx, Path p) {
            // relativize 计算 p 相对于 root 的路径，例如 root=C:\share、p=C:\share\a.txt
            // 得到 a.txt。再统一替换 Windows 反斜杠为 URL 风格的斜杠。
            String rel = root.relativize(p).toString().replace('\\', '/');
            return Json.obj("root", rootIdx, "root_path", root.toString(), "rel", rel);
        }

        /**
         * 生成图片缩略图（JPEG 字节数组）。
         * <p>
         * 规则：配置关闭缩略图、扩展名不支持、解码失败或格式无法写出时返回 null，
         * 调用方会退回到直接发送原图。缩略图只缩小不放大：小图保持原尺寸。
         *
         * @param path 原图路径
         * @return JPEG 字节数组，失败时返回 null
         */
        private byte[] thumbnail(Path path) {
            // 配置项 thumbnail 为 false 时完全禁用，节省 CPU。
            if (!config.thumbnail) {
                return null;
            }
            String ext = extension(path.getFileName().toString());
            // 只处理 ImageIO 能可靠解码的位图格式。
            if (!THUMBNAILABLE.contains(ext)) {
                return null;
            }
            try {
                // ImageIO.read 会按文件头自动识别格式并解码成内存图像；无法识别时返回 null。
                BufferedImage src = ImageIO.read(path.toFile());
                // 无法解码（损坏或非图片）：放弃缩略图，调用方会回退原图。
                if (src == null) {
                    return null;
                }
                int w = src.getWidth();
                int h = src.getHeight();
                // 计算缩放比例：用最长边与 480 比较，取较小的比例。
                // Math.min(1.0, ...) 保证比例不超过 1，即小图不会被放大。
                // (double) 强制浮点除法，避免整数除法把 480/800 算成 0。
                double scale = Math.min(1.0, THUMB_SIZE / (double) Math.max(w, h));
                // 四舍五入到整数像素，并保证至少 1 像素（避免生成 0 宽图像抛异常）。
                int nw = Math.max(1, (int) Math.round(w * scale));
                int nh = Math.max(1, (int) Math.round(h * scale));
                // 创建目标图像，TYPE_INT_RGB 表示不带透明通道的 24 位 RGB。
                BufferedImage dst = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                // Graphics2D 是 Java2D 的绘图上下文，用来在目标图像上“画”缩放后的原图。
                Graphics2D g = dst.createGraphics();
                try {
                    // 先铺白底：带透明通道的 PNG 转成无 alpha 的 JPEG 时，透明区域会变黑，
                    // 先填白可以避免这个问题。
                    g.setColor(Color.WHITE);
                    g.fillRect(0, 0, nw, nh);
                    // 双线性插值：缩放时比最近邻更平滑。
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    // 把原图绘制到 (0,0)，并缩放到 nw x nh。
                    g.drawImage(src, 0, 0, nw, nh, null);
                } finally {
                    // Graphics2D 持有本地图形资源，必须 dispose；放 finally 保证异常时也释放。
                    g.dispose();
                }
                // ByteArrayOutputStream 把写出的字节保存在内存数组中，适合小体积缩略图。
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                // ImageIO.write 返回 boolean：是否有支持 "jpg" 的编码器。
                // 三元运算符：写成功就取字节数组，否则返回 null。
                return ImageIO.write(dst, "jpg", out) ? out.toByteArray() : null;
            } catch (Exception e) {
                // 损坏的图片、内存不足等任何问题都不应让下载失败，交给调用方回退原图。
                return null;
            }
        }

        // --------------------------------------------------------------
        // 请求工具
        // --------------------------------------------------------------

        /** 判断当前请求是否为只读方法（GET 或 HEAD）。文件读取接口只允许这两种方法。 */
        private boolean isReadMethod() {
            return "GET".equals(method) || "HEAD".equals(method);
        }

        /**
         * 解析查询参数 {@code root} 并做边界检查。
         *
         * @return 合法的共享根下标；缺失、非数字或越界时返回默认值 0
         */
        private int parseRootIndex() {
            int idx = parseInt(query.get("root"), 0);
            // 三元运算符：在合法范围内就用 idx，否则回退到 0，避免 IndexOutOfBounds。
            return idx >= 0 && idx < config.roots.size() ? idx : 0;
        }

        /** 返回指定下标的共享根路径。调用前必须保证下标合法。 */
        private Path rootAt(int index) {
            return config.roots.get(index);
        }

        /**
         * 提取会话令牌，支持两种携带方式（按优先级）：
         * <ol>
         *   <li>请求头 {@code Authorization: Bearer <token>}</li>
         *   <li>查询参数 {@code ?token=<token>}（便于 &lt;img&gt;/&lt;video&gt; 等无法自定义头的场景）</li>
         * </ol>
         *
         * @return 令牌字符串；没有时返回空串而不是 null，简化后续判断
         */
        private String bearerOrQueryToken() {
            String header = ex.getRequestHeaders().getFirst("Authorization");
            // "Bearer " 共 7 个字符（B-e-a-r-e-r + 空格），substring(7) 正好取到令牌部分。
            if (header != null && header.startsWith("Bearer ")) {
                return header.substring(7).trim();
            }
            String q = query.get("token");
            // Map.get 在键不存在时返回 null；统一转成空串，避免调用方判空。
            return q == null ? "" : q;
        }

        /**
         * 读取令牌并校验会话。
         * <p>
         * 副作用：把令牌保存到字段 token，供后续 revoke 等操作使用。
         *
         * @return 有效会话；未携带令牌、令牌过期或已被吊销时返回 null
         */
        private Auth.Session currentSession() {
            token = bearerOrQueryToken();
            return auth.sessions.validate(token);
        }

        /**
         * 读取并解析 JSON 请求体，带有 64 KiB 的大小上限。
         * <p>
         * 两道防线：
         * <ol>
         *   <li>先看 Content-Length 头，声明就超限的直接拒绝，不读取正文；</li>
         *   <li>再按上限 +1 字节实际读取，防止客户端虚报长度。</li>
         * </ol>
         * 读取失败或超限时返回空 Map（同时已发送错误响应），调用方继续处理也不会 NPE。
         *
         * @return 解析后的 JSON 对象；空请求体或错误时返回空的 LinkedHashMap
         * @throws IOException 读取请求体失败（通常是客户端断开）
         */
        private Map<String, Object> readJsonBody() throws IOException {
            // Content-Length 是 HTTP 头，声明请求体的字节数；chunked 模式下可能不存在。
            String declared = ex.getRequestHeaders().getFirst("Content-Length");
            // 只有客户端声明了长度才做预检查；chunked 请求没有这个头。
            if (declared != null) {
                try {
                    long n = Long.parseLong(declared);
                    // 声明长度已超限：直接 413，不读取正文。
                    if (n > MAX_BODY) {
                        // 413 Payload Too Large：在读取正文前就拒绝，避免占用内存。
                        sendError(413, "请求体过大");
                        return new LinkedHashMap<>();
                    }
                } catch (NumberFormatException ignored) {
                    // 头字段不是合法数字时无法预判，交给下面的实际读取来限制。
                }
            }
            byte[] data;
            // try-with-resources 自动关闭请求体输入流，释放连接相关资源。
            // readNBytes(n) 最多读 n 字节，读满或到达流末尾就返回；
            // 这里多读 1 字节，用来判断“是否超过上限”。
            try (InputStream in = ex.getRequestBody()) {
                data = in.readNBytes(MAX_BODY + 1);
            }
            // 统计请求体流量（Ctx 字段，最终在 run() 的 finally 中汇总）。
            inBytes += data.length;
            // 实际读取超限（客户端可能虚报 Content-Length）：同样 413。
            if (data.length > MAX_BODY) {
                sendError(413, "请求体过大");
                return new LinkedHashMap<>();
            }
            // 空请求体：返回空 Map，Json.getString 会使用默认值。
            if (data.length == 0) {
                return new LinkedHashMap<>();
            }
            // 字节 -> 字符串必须指定字符集；UTF-8 与前端 JSON.stringify 的默认编码一致。
            return Json.parseObject(new String(data, StandardCharsets.UTF_8));
        }
    }

    // ------------------------------------------------------------------
    // 静态与路径工具
    // ------------------------------------------------------------------

    /**
     * 服务对象创建的时刻，单位毫秒。
     * <p>
     * 注意它位于 Ctx 内部类之外、Server 类体末尾：这是实例字段，构造 Server 时初始化。
     * 用于 /api/info 计算 uptime，本身不可变，多线程读取安全。
     */
    private final long startedAt = System.currentTimeMillis();

    /**
     * 从一次 HTTP 交换中提取客户端 IP。
     * <p>
     * getRemoteAddress 返回对端 Socket 地址；getAddress 取 InetAddress。
     * IPv6 映射地址（如 ::ffff:192.168.1.2）交给 Devices.normalizeIp 统一成 IPv4 形式。
     *
     * @param ex 当前请求
     * @return 规范化后的 IP；无法获取时返回 "unknown"
     */
    private static String clientIp(HttpExchange ex) {
        try {
            InetAddress addr = ex.getRemoteAddress().getAddress();
            // 地址不可用（例如连接已断开）：用 unknown 占位。
            if (addr == null) {
                // 未连接或地址未解析时可能为 null。
                return "unknown";
            }
            return Devices.normalizeIp(addr.getHostAddress());
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * 取 IP 中可用于访客名的后缀：只保留字母数字，再取最后 4 位。
     * <p>
     * 例如 "192.168.1.23" 清理后是 "192168123"，取最后 4 位得到 "8123"；
     * 若清理后不足 4 位则全部保留。
     *
     * @param ip 客户端 IP，可为 null
     * @return 非空后缀；IP 为空时返回 "0000"
     */
    private static String guestSuffix(String ip) {
        // 正则 [^0-9A-Za-z] 表示“不是数字或字母的字符”，replaceAll 把它们全部删掉。
        // 这样 IPv6 中的冒号、IPv4 中的点都不会进入用户名。
        String clean = ip == null ? "" : ip.replaceAll("[^0-9A-Za-z]", "");
        // 不足 4 位就全部保留；空串由下面替换成 0000。
        if (clean.length() <= 4) {
            // 空串时给 0000，保证访客名至少有一个可读后缀。
            return clean.isEmpty() ? "0000" : clean;
        }
        // substring(beginIndex) 从指定下标截到末尾，得到最后 4 个字符。
        return clean.substring(clean.length() - 4);
    }

    /**
     * 把字符串解析为 int，失败时返回默认值而不是抛异常。
     *
     * @param text     待解析文本，可为 null
     * @param fallback 解析失败时的返回值
     * @return 解析结果或 fallback
     */
    private static int parseInt(String text, int fallback) {
        try {
            // trim 去掉前后空白；Integer.parseInt 遇到非数字会抛 NumberFormatException。
            return text == null ? fallback : Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            // NumberFormatException 是 RuntimeException 的子类（非受检异常），
            // 这里捕获后降级为默认值，保证 URL 参数写错不会导致 500。
            return fallback;
        }
    }

    /**
     * 归一化“相对路径”：统一分隔符、去掉首尾斜杠。
     * <p>
     * 例如 {@code "\\a\\b\\"} -> {@code "a/b"}。注意它只做字符串整理，
     * 真正的安全校验在 {@link #safeJoin(Path, String)}。
     *
     * @param rel 原始相对路径，可为 null
     * @return 归一化后的路径；null 视为空串
     */
    private static String normalizeRel(String rel) {
        // null 表示没有相对路径，等价于根目录。
        if (rel == null) {
            return "";
        }
        // 把 Windows 反斜杠统一成正斜杠，trim 去掉首尾空白。
        String s = rel.replace('\\', '/').trim();
        // while 循环：如果开头有多个 '/'，逐个删除，直到没有为止。
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        // 同理删除末尾所有 '/'。
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    /**
     * 取文件名的扩展名（包含点，统一小写）。
     *
     * @param name 文件名，例如 "Photo.JPG"
     * @return ".jpg"；没有扩展名时返回空串
     */
    private static String extension(String name) {
        // lastIndexOf 找最后一个点，避免 "a.b.txt" 只取到 ".b"。
        int dot = name.lastIndexOf('.');
        // 没有点时返回空串；toLowerCase(Locale.ROOT) 避免区域设置影响。
        return dot < 0 ? "" : name.substring(dot).toLowerCase(Locale.ROOT);
    }

    /**
     * 推断文件的 Content-Type。
     * <p>
     * 先查内置 MIME 表（快且结果稳定），查不到再让操作系统探测；
     * 仍无法确定时使用 application/octet-stream（任意二进制流），
     * 浏览器通常会下载而不是直接显示。
     *
     * @param path 文件路径
     * @return 带 charset（文本类）或纯 MIME 类型
     */
    private static String contentType(Path path) {
        String name = path.getFileName().toString();
        String ext = extension(name);
        String known = MIME.get(ext);
        // 内置映射表命中：直接返回，既快又不受操作系统配置影响。
        if (known != null) {
            return known;
        }
        try {
            // probeContentType 依赖操作系统的文件关联/注册表，结果可能为 null。
            String probed = Files.probeContentType(path);
            // isBlank 判断字符串是否只含空白（Java 11+）。
            if (probed != null && !probed.isBlank()) {
                return probed;
            }
        } catch (IOException ignored) {
            // fallback
        }
        return "application/octet-stream";
    }

    /**
     * 为文件生成 ETag（实体标签），用于缓存校验。
     * <p>
     * 这里用“路径哈希 + 文件大小 + 最后修改时间”组合：任一变化都会改变 ETag。
     * 它不是内容哈希，但计算极快，足以应对“文件是否更新”的判断。
     *
     * @param path  文件路径
     * @param attrs 已读取的文件属性
     * @return 带双引号的 ETag 字符串，例如 {@code "1a2b-3c-17f..."}
     */
    private static String etag(Path path, BasicFileAttributes attrs) {
        // hashCode 是 int，可能为负；toUnsignedString(..., 16) 按无符号数转十六进制，避免负号。
        // 各段用 '-' 分隔，双引号是 HTTP ETag 语法要求的。
        return "\"" + Integer.toUnsignedString(path.toString().hashCode(), 16)
                + "-" + Long.toHexString(attrs.size())
                + "-" + Long.toHexString(attrs.lastModifiedTime().toMillis()) + "\"";
    }

    /**
     * 判断请求头 If-None-Match 是否命中当前 ETag。
     * <p>
     * 该头可能包含多个 ETag（逗号分隔），也可能带弱校验前缀 W/。
     * 这里逐个比较，同时兼容“客户端带了引号/没带引号”的情况。
     *
     * @param header 客户端发来的 If-None-Match 值
     * @param etag   服务器计算的 ETag
     * @return 命中返回 true（应回 304）
     */
    private static boolean etagMatches(String header, String etag) {
        String normalized = etag;
        // split(",") 把 "a, b, c" 拆成数组；增强 for 逐个取出。
        for (String part : header.split(",")) {
            String p = part.trim();
            // 去掉弱校验前缀 W/ 后再比较。
            if (p.startsWith("W/")) {
                // 弱校验前缀，去掉后按强校验比较，简化处理。
                p = p.substring(2);
            }
            // 两种写法都接受：客户端原样带引号，或去掉引号后再补上。
            if (p.equals(normalized) || ("\"" + p + "\"").equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 解析 HTTP Range 请求头，返回闭区间 {@code [start, end]}。
     * <p>
     * 支持三种常见形式：
     * <ul>
     *   <li>{@code bytes=0-499}：前 500 字节；</li>
     *   <li>{@code bytes=500-}：从 500 字节到文件末尾；</li>
     *   <li>{@code bytes=-500}：最后 500 字节（后缀范围）。</li>
     * </ul>
     * 只处理第一个区间；多区间请求（逗号分隔）退化为第一段。
     *
     * @param header 完整的 Range 头，必须以 "bytes=" 开头
     * @param size   文件总字节数
     * @return 长度为 2 的 long 数组 {start, end}；不合法返回 null
     */
    private static long[] parseRange(String header, long size) {
        try {
            // 去掉 "bytes=" 前缀，按逗号最多拆成 2 段并取第一段，再去空白。
            String spec = header.substring("bytes=".length()).split(",", 2)[0].trim();
            // 连字符分隔起止位置；没有连字符说明格式错误。
            int dash = spec.indexOf('-');
            // 没有连字符说明不是 "a-b" 形式，格式非法。
            if (dash < 0) {
                return null;
            }
            String a = spec.substring(0, dash).trim();
            String b = spec.substring(dash + 1).trim();
            long start;
            long end;
            // 起点为空表示后缀范围 "-N"；否则是 "a-" 或 "a-b"。
            if (a.isEmpty()) {
                // 形式 "-N"：请求最后 N 字节。
                long suffix = Long.parseLong(b);
                // 后缀长度必须为正数，0 或负数都不合法。
                if (suffix <= 0) {
                    return null;
                }
                // 文件比 N 小时从 0 开始，否则从 size-N 开始。
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                // 形式 "a-" 或 "a-b"。
                start = Long.parseLong(a);
                // b 为空表示到末尾；否则 end 不能超过 size-1（客户端可能多要）。
                end = b.isEmpty() ? size - 1 : Math.min(Long.parseLong(b), size - 1);
            }
            // 统一校验：空文件、负起点、起点越界、起点大于终点都非法。
            if (size <= 0 || start < 0 || start >= size || start > end) {
                return null;
            }
            // Java 方法只能返回一个值，这里用 long 数组打包两个数。
            return new long[]{start, end};
        } catch (RuntimeException e) {
            // NumberFormatException、StringIndexOutOfBoundsException 等都视为非法 Range。
            return null;
        }
    }

    /**
     * 将相对路径安全地拼接到 root 下，阻止 ../ 目录穿越与符号链接逃逸。
     * 返回 null 表示非法。
     * <p>
     * 处理步骤：
     * <ol>
     *   <li>用 toRealPath 取得共享根的真实路径（解析符号链接、统一大小写）；</li>
     *   <li>清理相对路径并 resolve 到根下，再 normalize 消除 ".." 和 "."；</li>
     *   <li>用 startsWith 确认结果仍在根目录内；</li>
     *   <li>若目标已存在，再对目标调用 toRealPath，防止“根内的符号链接指向根外”。</li>
     * </ol>
     * 这里选择“先规范化再检查”，而不是简单禁止 ".."，因此合法的子目录仍可访问。
     *
     * @param root 共享根目录（必须真实存在）
     * @param rel  用户提供的相对路径，可为 null
     * @return 规范化后的安全路径；路径非法、根不存在或发生 IO 错误时返回 null
     */
    public static Path safeJoin(Path root, String rel) {
        try {
            // toRealPath 会解析所有符号链接并返回绝对真实路径；根不存在时抛 IOException。
            Path realRoot = root.toRealPath();
            String cleaned = normalizeRel(rel);
            // resolve 拼接路径，normalize 处理 "a/../b" 这类片段。
            Path target = realRoot.resolve(cleaned).normalize();
            // 关键检查：规范化后必须仍以根路径开头，否则说明跳出了共享目录。
            if (!target.startsWith(realRoot)) {
                return null;
            }
            // 目标已存在时再解析一次真实路径，检查符号链接是否指向根外。
            if (Files.exists(target)) {
                // 目标存在时再取真实路径，防止“根内符号链接指向根外”绕过前缀检查。
                Path real = target.toRealPath();
                // 真实路径跳出了共享根：拒绝访问。
                if (!real.startsWith(realRoot)) {
                    return null;
                }
                return real;
            }
            // 目标尚不存在（例如即将上传/新建）：返回规范化路径即可。
            return target;
        } catch (Exception e) {
            // 任何路径解析失败都按“非法”处理，拒绝访问。
            return null;
        }
    }

    /**
     * 解析 URL 查询字符串（? 后面的部分）。
     * <p>
     * 例如 {@code "root=0&path=a%20b&path=c"} 会得到 root=0、path=a b，
     * 同名参数只保留第一个（putIfAbsent）。
     *
     * @param rawQuery 原始查询串，可为 null（表示没有查询参数）
     * @return 保持插入顺序的参数 Map，永不为 null
     */
    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> result = new LinkedHashMap<>();
        // 没有查询串（或为空）：直接返回空 Map。
        if (rawQuery == null || rawQuery.isEmpty()) {
            return result;
        }
        // 按 & 拆分每个键值对；增强 for 逐个处理。
        for (String pair : rawQuery.split("&")) {
            // 连续 && 或首尾 & 会产生空段，直接跳过。
            if (pair.isEmpty()) {
                continue;
            }
            // 等号左边是键，右边是值；没有等号时值按空串处理。
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            try {
                // URLDecoder 把 %E4%B8%AD 这类百分号编码还原成字符，
                // '+' 会按 application/x-www-form-urlencoded 规则还原成空格。
                key = URLDecoder.decode(key, StandardCharsets.UTF_8);
                value = URLDecoder.decode(value, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ignored) {
                // 非法百分号编码时保留原文
            }
            // 同名参数只保留第一次出现的值，避免后出现的值覆盖前端预期。
            result.putIfAbsent(key, value);
        }
        return result;
    }

    /**
     * 查询某个路径所在磁盘的可用空间，并格式化成人可读字符串（如 "12.3 GB"）。
     * <p>
     * 配置的共享目录可能尚不存在，因此从该路径逐级向上找第一个存在的父目录，
     * 再用它的 FileStore 查询可用空间。
     *
     * @param path 目录或文件路径
     * @return 格式化后的可用空间；无法查询时返回 "-"
     */
    private static String freeSpace(Path path) {
        try {
            Path p = path;
            // while：只要当前路径不存在且还有父目录，就继续向上。
            // 终止条件：p 为 null（已到根之上）或路径存在。
            while (p != null && !Files.exists(p)) {
                p = p.getParent();
            }
            // 一直向上也没找到存在的路径：无法查询可用空间。
            if (p == null) {
                return "-";
            }
            // FileStore 表示一块存储（分区/卷）；getUsableSpace 返回当前用户可用字节数。
            // 用 usable 而不是 total，是因为配额和保留空间会影响实际可写大小。
            return Devices.formatSize(Files.getFileStore(p).getUsableSpace());
        } catch (Exception e) {
            return "-";
        }
    }

    // ------------------------------------------------------------------
    // 字节计数流
    // ------------------------------------------------------------------

    /**
     * 带字节计数的输出流包装器。
     * <p>
     * 继承 {@link FilterOutputStream}：它把所有操作转发给内部的 {@code out}，
     * 我们只需在转发后累加计数。HttpServer 的响应体没有提供“已写多少字节”的查询，
     * 因此用这个包装器自己统计，用于 netOut 与设备流量。
     * <p>
     * 线程安全：不是线程安全的。每个 Ctx 创建自己的实例，只在当前请求线程中使用，
     * 因此无需同步；不要把同一个实例共享给多个线程。
     */
    private static final class CountingOutputStream extends FilterOutputStream {
        /** 已写出的字节总数，单位字节。默认 0；只在当前请求线程中累加。 */
        private long count;

        /**
         * @param out 被包装的真实输出流（这里是 HttpExchange 的响应体）
         */
        CountingOutputStream(OutputStream out) {
            // 调用父类构造器，把真实流保存到父类的 protected 字段 out 中。
            super(out);
        }

        /** 返回已写出的字节数。 */
        long count() {
            return count;
        }

        /**
         * 写单个字节（低 8 位有效）。
         *
         * @param b 要写出的字节
         * @throws IOException 底层流写入失败
         */
        @Override
        public void write(int b) throws IOException {
            out.write(b);
            // 成功写出后才计数，失败时不虚增流量。
            count++;
        }

        /**
         * 写字节数组的一部分。
         *
         * @param b   数据缓冲区
         * @param off 起始偏移
         * @param len 要写的字节数
         * @throws IOException 底层流写入失败
         */
        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            // 这里按 len 计数，而不是 b.length，因为可能只写了一段。
            count += len;
        }

        /**
         * 刷新缓冲区，把数据真正推送到客户端。
         *
         * @throws IOException 底层流刷新失败
         */
        @Override
        public void flush() throws IOException {
            out.flush();
        }
    }
}
