/*
 * 文件：Config.java（服务器配置中心）
 * ================================
 *
 * <p>作用：集中保存服务器运行所需的全部配置项，并提供项目目录探测、局域网 IP
 * 探测、默认共享目录准备等静态工具方法。配置对象只存在于内存中，由命令行参数
 * 或管理控制台创建，不会写入配置文件。</p>
 *
 * <p>项目中的位置：本文件位于项目根目录（默认包），是整个 Java 版程序的
 * “配置中心”，其他类都从这里读取运行参数。</p>
 *
 * <p>主要类与方法概览：</p>
 * <ul>
 *   <li>{@link Config}：配置数据载体；</li>
 *   <li>{@code create(...)}：工厂方法，统一组装配置并创建数据目录；</li>
 *   <li>{@code findProjectDir()}：定位包含 web 子目录的项目根目录；</li>
 *   <li>{@code prepareDefaultShareRoot(...)}：创建默认共享目录与欢迎文件；</li>
 *   <li>{@code getLanIp()} / {@code getLanIpQuick()}：探测局域网 IPv4 地址；</li>
 *   <li>{@code networkInterfaces()} / {@code formatMac(...)}：网卡信息展示。</li>
 * </ul>
 *
 * <p>与其他文件的关系：{@code Main} 解析命令行参数后调用 {@code Config.create(...)}
 * 生成配置；{@code Server}、{@code Auth}、{@code ConsoleFrame} 等读取其中的端口、
 * 共享目录、限速、二维码开关等字段。</p>
 */

// IOException 是“受检异常”：文件读写失败时必须显式捕获或声明抛出。
import java.io.IOException;
// Inet4Address 表示 IPv4 地址，用来把 IPv4 与 IPv6 地址区分开。
import java.net.Inet4Address;
// InetAddress 是 IP 地址的通用抽象，既可能是 IPv4 也可能是 IPv6。
import java.net.InetAddress;
// NetworkInterface 代表一块网卡（物理网卡或虚拟网卡）。
import java.net.NetworkInterface;
// Socket 用于建立一个 TCP 连接；这里只借用它探测本机出口 IP。
import java.net.Socket;
// StandardCharsets.UTF_8 提供 UTF-8 字符集常量，避免手写编码名称。
import java.nio.charset.StandardCharsets;
// Files 是 NIO 提供的文件工具类，包含创建目录、判断文件、读写文本等静态方法。
import java.nio.file.Files;
// Path 是 NIO 的路径抽象，比 java.io.File 更现代，支持 resolve 等组合操作。
import java.nio.file.Path;
// ArrayList 是可动态扩容的数组列表，用来保存多个共享根目录。
import java.util.ArrayList;
// Collections.list(...) 可以把 Enumeration 转成 List，方便使用增强 for 循环。
import java.util.Collections;
// LinkedHashSet 是去重集合，同时保留元素插入顺序。
import java.util.LinkedHashSet;
// List 是有序集合接口，声明变量时优先使用接口类型。
import java.util.List;
// Set 是不允许重复元素的集合接口。
import java.util.Set;

/**
 * 服务器配置（对应 Python 项目的 Config）。
 *
 * <p>本类被声明为 {@code final}，表示不允许被继承；所有字段都是 public，
 * 方便其他类直接读取。配置对象通常在启动阶段创建一次，之后只读不写，
 * 因此没有做额外的同步处理。</p>
 */
public final class Config {

    /** 程序版本号，会显示在启动横幅、帮助信息和网页标题中。 */
    public static final String VERSION = "1.0.0";
    /** 应用名称，用于窗口标题等需要人类可读名称的地方。 */
    public static final String APP_NAME = "局域网文件共享 - Java 版";
    /** 默认监听端口；0～65535 中 8080 常被用作 Web 服务备用端口。 */
    public static final int DEFAULT_PORT = 8080;
    /** 默认监听地址：0.0.0.0 表示监听本机所有网卡，局域网内其他设备才能访问。 */
    public static final String DEFAULT_HOST = "0.0.0.0";

    /**
     * 默认隐藏的系统目录 / 文件。
     *
     * <p>{@code Set.of(...)} 是 Java 9 引入的静态工厂方法，一次传入多个元素即可
     * 创建“不可变集合”（不能 add/remove）。集合中的名字在文件列表中会被过滤掉，
     * 避免用户看到 .git、回收站等无关内容。</p>
     */
    public static final Set<String> DEFAULT_HIDDEN = Set.of(
            ".git", ".svn", "__pycache__", "System Volume Information",
            "$RECYCLE.BIN", "Recycle.Bin", "Thumbs.db", "desktop.ini");

    /** 监听地址，默认 0.0.0.0；改为 127.0.0.1 时只有本机能访问。 */
    public String host = DEFAULT_HOST;
    /** 监听端口，默认 8080；端口被占用时可通过 --port 参数修改。 */
    public int port = DEFAULT_PORT;
    /** 共享根目录列表，可以有多个；final 表示列表引用不变，但内容仍可 add。 */
    public final List<Path> roots = new ArrayList<>();
    /**
     * 需要隐藏的名称集合。使用 LinkedHashSet 复制默认集合，
     * 既去重又保留默认顺序，后续还可以动态添加用户指定的隐藏项。
     */
    public Set<String> hidden = new LinkedHashSet<>(DEFAULT_HIDDEN);
    /** 全局限速，单位 KB/s；0 表示不限速。 */
    public int maxBandwidthKbps = 0;
    /** 是否生成图片缩略图；true 表示列表页可以显示图片预览。 */
    public boolean thumbnail = true;
    /** 是否启用二维码登录；关闭后只能手动输入用户名和密码。 */
    public boolean qrEnabled = true;
    /** 启动时是否重置 admin 密码；true 表示每次启动生成新的随机初始密码。 */
    public boolean resetAdminPassword = true;

    /** 项目根目录（包含 web、data 等子目录），由 create 方法规范化后赋值。 */
    public Path projectDir;
    /** 网页静态资源目录，固定为“项目根目录/web”。 */
    public Path webDir;
    /** 运行数据目录，固定为“项目根目录/data”，保存账户、计时等数据。 */
    public Path dataDir;

    /**
     * 无参构造器：使用字段声明处的默认值创建一个“空配置”。
     *
     * <p>它主要供本类的 {@code create(...)} 工厂方法使用；外部代码一般应调用
     * {@code create(...)}，以确保 projectDir、dataDir 等关键路径已经设置。</p>
     */
    public Config() {
    }

    /**
     * 工厂方法：根据启动参数创建一份完整配置。
     *
     * <p>所谓“工厂方法”，就是一个返回本类实例的 static 方法。它比直接 new
     * 更能保证对象创建后处于可用状态，例如这里会补齐 web/data 路径并创建数据目录。</p>
     *
     * @param projectDir         项目根目录，方法内部会转成绝对路径并消除“..”等冗余片段
     * @param shareRoot          共享根目录，同样会规范化后放入 roots 列表
     * @param port               监听端口
     * @param host               监听地址
     * @param maxBandwidthKbps   全局限速（KB/s），负数会被修正为 0
     * @param resetAdminPassword 是否在启动时重置 admin 密码
     * @param qrEnabled          是否启用二维码登录
     * @return 组装好的配置对象
     */
    public static Config create(Path projectDir, Path shareRoot, int port, String host,
                                int maxBandwidthKbps, boolean resetAdminPassword,
                                boolean qrEnabled) {
        // 先创建一个使用默认值的配置对象，再逐项覆盖需要定制的字段。
        Config cfg = new Config();
        // toAbsolutePath() 把相对路径转成绝对路径；normalize() 去掉“.”“..”等冗余部分，
        // 避免后续比较路径或拼接子目录时出现不一致。
        cfg.projectDir = projectDir.toAbsolutePath().normalize();
        // resolve("web") 在父路径后拼接一个子路径，相当于 projectDir/web。
        cfg.webDir = cfg.projectDir.resolve("web");
        // 同理得到数据目录 projectDir/data。
        cfg.dataDir = cfg.projectDir.resolve("data");
        // 共享目录也规范化后加入列表；roots 是 List，所以可以有多个共享根。
        cfg.roots.add(shareRoot.toAbsolutePath().normalize());
        cfg.port = port;
        cfg.host = host;
        // Math.max(0, x) 保证限速值不会是负数；0 表示不限速。
        cfg.maxBandwidthKbps = Math.max(0, maxBandwidthKbps);
        cfg.resetAdminPassword = resetAdminPassword;
        cfg.qrEnabled = qrEnabled;
        try {
            // NIO 的 Files.createDirectories 会一次性创建缺失的多级目录；
            // 如果目录已存在，它不会报错。
            Files.createDirectories(cfg.dataDir);
        } catch (IOException ignored) {
            // 数据目录创建失败时，后续写账户/计时文件会给出更明确的错误。
            // 这里刻意忽略异常，让程序仍能启动并在真正需要写文件时再报错。
        }
        // 返回已经组装完成的配置对象。
        return cfg;
    }

    /**
     * 返回“主共享目录”：列表为空时退回项目目录，否则取第一个共享根。
     *
     * <p>这里用了三元运算符 {@code 条件 ? 值1 : 值2}：条件为真取值1，否则取值2。
     * 它适合这种简单的二选一，比写完整的 if/else 更紧凑。</p>
     *
     * @return 主共享目录的 Path
     */
    public Path primaryRoot() {
        return roots.isEmpty() ? projectDir : roots.get(0);
    }

    /**
     * 判断某个文件名是否需要隐藏。
     *
     * <p>规则有两条：名字出现在 hidden 集合中，或者以“.”开头且长度大于 1。
     * 后者用于隐藏 Linux 风格的配置/隐藏文件（如 .gitignore），但单独的“.”
     * 和“..”是目录本身与父目录，不能隐藏，所以要求长度大于 1。</p>
     *
     * <p>表达式中的 {@code &&} 和 {@code ||} 具有“短路”特性：左边已经能确定结果时，
     * 右边不会再执行，因此 name 为 null 时不会触发空指针异常。</p>
     *
     * @param name 文件名（不含路径）
     * @return true 表示应隐藏
     */
    public boolean isHidden(String name) {
        return name != null && (hidden.contains(name) || (name.startsWith(".") && name.length() > 1));
    }

    // ------------------------------------------------------------------
    // 路径探测
    // ------------------------------------------------------------------

    /**
     * 找到项目根目录：优先 -Dlfs.home，其次“当前目录含 web/”，
     * 最后从 class 文件位置向上查找。这样无论从命令行、bat 还是 IDE 启动都能定位资源。
     *
     * <p>所谓“项目根目录”，这里以是否包含 web 子目录作为判断标准。找到后，
     * 程序就能稳定地定位 web 静态页面、data 数据目录等资源，不受启动目录影响。</p>
     *
     * <p>本方法不抛异常：所有探测失败的情况都会退回当前工作目录。</p>
     *
     * @return 项目根目录的绝对路径（找不到时返回当前工作目录）
     */
    public static Path findProjectDir() {
        // System.getProperty 读取 JVM 启动参数，例如 java -Dlfs.home=E:\Java\Test。
        String home = System.getProperty("lfs.home");
        // isBlank() 判断字符串是否只由空白字符组成（Java 11 新增）。
        if (home != null && !home.isBlank()) {
            // Path.of 把字符串转成 Path；再转绝对路径并规范化。
            Path p = Path.of(home).toAbsolutePath().normalize();
            // 只有确实包含 web 目录时才认可这个候选路径。
            if (Files.isDirectory(p.resolve("web"))) {
                return p;
            }
        }
        // Path.of("") 表示“当前工作目录”，即启动 java 命令时所在的目录。
        Path cwd = Path.of("").toAbsolutePath().normalize();
        // 如果当前目录下就有 web，说明它很可能就是项目根目录。
        if (Files.isDirectory(cwd.resolve("web"))) {
            return cwd;
        }
        try {
            // getProtectionDomain().getCodeSource().getLocation() 能拿到本类
            // 被加载的位置：可能是 build/classes 目录，也可能是某个 jar 文件。
            // toURI() 把它转成 URI，再用 Path.of 转成文件系统路径。
            Path code = Path.of(Config.class.getProtectionDomain().getCodeSource()
                    .getLocation().toURI());
            // 如果加载位置是一个 .class 文件，则先退到它所在的目录。
            if (Files.isRegularFile(code)) {
                code = code.getParent();
            }
            // 从 class 所在目录开始逐级向上查找，直到 p 变成 null（到达根目录）。
            // 这是“从下往上找标记文件/目录”的常见写法。
            for (Path p = code; p != null; p = p.getParent()) {
                if (Files.isDirectory(p.resolve("web"))) {
                    return p;
                }
            }
        } catch (Exception ignored) {
            // 使用当前目录兜底
            // 某些安全管理器或特殊类加载器可能不允许获取 CodeSource，此时忽略即可。
        }
        // 三种方式都失败时，返回当前工作目录，保证方法总有返回值。
        return cwd;
    }

    /**
     * 默认共享目录：项目下的“共享目录”。首次运行自动创建并放入欢迎文件。
     *
     * <p>使用 {@code Files.writeString(..., StandardCharsets.UTF_8)} 明确指定 UTF-8 编码，
     * 避免在中文 Windows 上使用系统默认编码（GBK）导致中文乱码。</p>
     *
     * @param projectDir 项目根目录
     * @return 默认共享目录的绝对路径
     * @throws IOException 当目录或欢迎文件创建失败时抛出（受检异常，调用方必须处理）
     */
    public static Path prepareDefaultShareRoot(Path projectDir) throws IOException {
        // 在项目根目录下拼接“共享目录”，并转成绝对、规范化路径。
        Path root = projectDir.resolve("共享目录").toAbsolutePath().normalize();
        // 创建该目录（已存在时不会报错，也不会清空里面的内容）。
        Files.createDirectories(root);
        // 欢迎文件的完整路径。
        Path welcome = root.resolve("欢迎使用.txt");
        // 只在文件不存在时写入，避免每次启动覆盖用户可能修改过的内容。
        if (!Files.exists(welcome)) {
            // 文本块（text block）使用三个双引号包围多行字符串，Java 15 起正式支持。
            // 它会自动去掉每行公共的缩进，并保留换行，适合写说明文字。
            String text = """
                    这里是默认共享目录
                    ====================

                    把你想要在手机 / 平板上浏览的文件复制到这个文件夹里，
                    然后在浏览器中刷新页面即可看到。

                    也可以在启动参数中使用：
                        --dir "E:\\"        共享整个 E 盘
                        --dir "D:\\资料"    共享指定文件夹

                    安全提示：不要共享包含密码、私钥等敏感内容的目录。
                    """;
            // 以 UTF-8 编码把说明文字写入文件；文件不存在时自动创建。
            Files.writeString(welcome, text, StandardCharsets.UTF_8);
        }
        // 返回默认共享目录，供配置和服务器使用。
        return root;
    }

    // ------------------------------------------------------------------
    // 网络信息
    // ------------------------------------------------------------------

    /**
     * 获取本机局域网 IPv4 地址（优先热点网段，其次外网出口，最后枚举网卡）。
     *
     * <p>返回值用于生成“手机访问地址”和二维码。探测失败时退回 127.0.0.1，
     * 此时只有本机能访问服务器。</p>
     *
     * @return 形如 192.168.1.10 的 IPv4 地址字符串
     */
    public static String getLanIp() {
        // 1. 优先探测“移动热点”网段：Windows 移动热点固定使用 192.168.137.x，
        //    iOS / 安卓共享热点常用 172.20.10.x。手机连到电脑热点时，只有这个
        //    地址能从手机访问到本机，因此必须优先用它生成二维码。
        String quick = getLanIpQuick();
        if (quick != null) {
            return quick;
        }

        // 2. 通过外网路由探测出口网卡 IP（普通“同一 Wi-Fi”场景最准确）。
        // try-with-resources 语法：圆括号里声明的 Socket 会在代码块结束时自动 close()，
        // 即使中途抛异常也会关闭，避免资源泄漏。
        try (Socket socket = new Socket()) {
            // 尝试连接 Google DNS 的 80 端口，超时 300 毫秒。
            // 这里并不是真的要访问网页，而是让操作系统选择“默认出口网卡”，
            // 然后通过 getLocalAddress() 反查这块网卡使用的本机 IP。
            // 使用全限定名 java.net.InetSocketAddress，是为了省去额外的 import。
            socket.connect(new java.net.InetSocketAddress("8.8.8.8", 80), 300);
            String ip = socket.getLocalAddress().getHostAddress();
            // 只接受私有网段地址；公网地址或回环地址都不适合给局域网设备使用。
            if (isPrivateIpv4(ip)) {
                return ip;
            }
        } catch (Exception ignored) {
            // 无外网路由时回退到 127.0.0.1
            // 例如电脑没有联网，连接会超时或报错，此时忽略异常继续往下走。
        }
        // 所有探测都失败：返回回环地址，保证调用方拿到一个合法字符串。
        return "127.0.0.1";
    }

    /**
     * 快速版本：只枚举网卡（含虚拟网卡），不做任何网络连接，
     * 可以安全地在界面线程里按秒调用。
     *
     * @return 找到的 IPv4 地址；一个都没找到时返回 null
     */
    public static String getLanIpQuick() {
        // 先检查热点网段，保证手机通过热点访问时地址正确。
        String hotspot = findHotspotIp();
        if (hotspot != null) {
            return hotspot;
        }
        // best 用来暂存“不是私有网段”的第一个地址，作为最后备选。
        String best = null;
        try {
            // NetworkInterface.getNetworkInterfaces() 返回 Enumeration（老式迭代器），
            // Collections.list(...) 把它包装成 List，才能使用增强 for 循环。
            // 外层循环：遍历本机每一块网卡。
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                // isUp() 表示网卡已启用；isLoopback() 表示回环网卡（127.0.0.1），
                // 这两类网卡都不能代表局域网地址，直接跳过。
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                // 内层循环：遍历该网卡上绑定的所有 IP 地址（可能同时有 IPv4/IPv6）。
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    // instanceof 模式匹配：先判断类型，再把 addr 当成 Inet4Address 使用。
                    // 同时排除回环地址，确保拿到的是真正的 IPv4。
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        // 私有网段（10.x、172.16-31.x、192.168.x、169.254.x）优先返回。
                        if (isPrivateIpv4(ip)) {
                            return ip;
                        }
                        // 不是私有地址也先记下来，等所有网卡都找不到私有地址时再用。
                        if (best == null) {
                            best = ip;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 忽略
            // 枚举网卡在某些系统上可能因权限问题失败，此时返回 null 即可。
        }
        // 没有私有地址时返回备选地址；仍然没有则为 null。
        return best;
    }

    /**
     * 查找“移动热点”类型的 IPv4 地址（含虚拟网卡）。
     * Windows 移动热点：192.168.137.x；Apple 个人热点：172.20.10.x。
     *
     * @return 匹配到的热点地址；没有则返回 null
     */
    private static String findHotspotIp() {
        try {
            // 外层循环：遍历所有网卡，包括虚拟网卡（热点通常就是虚拟网卡）。
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                // 内层循环：遍历该网卡上的所有地址。
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    // 必须同时满足“是 IPv4”且“不是回环地址”，否则跳过。
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) {
                        continue;
                    }
                    String ip = addr.getHostAddress();
                    // 通过前缀判断是否为常见热点网段。
                    if (ip.startsWith("192.168.137.") || ip.startsWith("172.20.10.")) {
                        return ip;
                    }
                }
            }
        } catch (Exception ignored) {
            // 忽略
        }
        return null;
    }

    /**
     * 判断一个字符串是否为“私有 IPv4 地址”（含链路本地地址）。
     *
     * <p>私有网段包括：10.0.0.0/8、172.16.0.0/12、192.168.0.0/16，
     * 以及 169.254.0.0/16（链路本地，常见于没有 DHCP 时的自动地址）。</p>
     *
     * @param ip 待判断的字符串，可能为 null
     * @return true 表示属于上述私有网段
     */
    public static boolean isPrivateIpv4(String ip) {
        // 先排除 null，避免后面调用 split 时空指针。
        if (ip == null) {
            return false;
        }
        // split 的参数是正则表达式，点号“.”在正则中表示任意字符，
        // 因此必须写成“\.”；Java 字符串里反斜杠还要再转义一次，所以是 "\\."。
        String[] parts = ip.split("\\.");
        // 合法的 IPv4 必须恰好由 4 段组成。
        if (parts.length != 4) {
            return false;
        }
        try {
            // 把前两段转成整数，后两段只做格式校验（解析失败会进入 catch）。
            int a = Integer.parseInt(parts[0]);
            int b = Integer.parseInt(parts[1]);
            // 逐条匹配私有网段：
            // 10.x.x.x；172.16.x.x 到 172.31.x.x；192.168.x.x；169.254.x.x。
            return a == 10
                    || (a == 172 && b >= 16 && b <= 31)
                    || (a == 192 && b == 168)
                    || (a == 169 && b == 254);
        } catch (NumberFormatException e) {
            // 某一段不是数字（例如 “abc”），说明不是合法 IPv4。
            return false;
        }
    }

    /**
     * 列出本机可用网卡名称、地址、MAC，用于控制台“网络信息”。
     *
     * @return 每个元素是一行人类可读的网卡描述；没有可用网卡时返回空列表
     */
    public static List<String> networkInterfaces() {
        List<String> lines = new ArrayList<>();
        try {
            // 外层循环：遍历所有网卡。
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                // 跳过未启用和回环网卡。
                if (!nic.isUp() || nic.isLoopback()) {
                    continue;
                }
                // getHardwareAddress() 返回 MAC 的原始字节数组，可能为 null。
                String mac = formatMac(nic.getHardwareAddress());
                List<String> addrs = new ArrayList<>();
                // 内层循环：只收集该网卡的 IPv4 地址。
                for (InetAddress addr : Collections.list(nic.getInetAddresses())) {
                    if (addr instanceof Inet4Address) {
                        addrs.add(addr.getHostAddress());
                    }
                }
                // 没有 IPv4 地址的网卡（例如只有 IPv6）不展示，避免信息噪音。
                if (!addrs.isEmpty()) {
                    // String.join 用指定分隔符把列表拼成一个字符串。
                    // 有 MAC 时追加两个空格和 MAC，没有则不加。
                    lines.add(nic.getDisplayName() + "  " + String.join(", ", addrs)
                            + (mac.isEmpty() ? "" : "  " + mac));
                }
            }
        } catch (Exception ignored) {
            // 忽略
        }
        return lines;
    }

    /**
     * 把 MAC 地址的字节数组格式化成“AA:BB:CC:DD:EE:FF”。
     *
     * <p>Java 的 byte 是有符号的（-128～127），直接格式化负数会得到很长很怪的结果，
     * 因此要先和 0xFF 做按位与，把它提升为 0～255 的无符号整数。</p>
     *
     * @param bytes 6 字节的 MAC 地址；null 或空数组返回空字符串
     * @return 大写、冒号分隔的 MAC 字符串
     */
    public static String formatMac(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        // 增强 for 循环：逐个取出 MAC 的每个字节。
        for (byte b : bytes) {
            // 不是第一个字节时先补一个冒号。
            if (!sb.isEmpty()) {
                sb.append(':');
            }
            // "%02X" 表示输出两位十六进制、不足两位补 0、字母大写。
            // b & 0xFF 把有符号 byte 转成 0～255 的 int。
            sb.append(String.format("%02X", b & 0xFF));
        }
        return sb.toString();
    }
}
