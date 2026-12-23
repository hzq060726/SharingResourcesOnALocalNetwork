/*
 * @author: HZQ
 * @date: 2026/10/19 23:00
 * 文件：Main.java（程序启动入口）
 * ==============================
 *
 * <p>作用：解析命令行参数、确定共享目录、选择“有界面 / 无界面”两种运行模式，
 * 并负责创建服务器与控制台窗口。它是整个 Java 版程序被执行时最先进入的类。</p>
 *
 * <p>项目中的位置：位于项目根目录（默认包），是启动链条的第一环：
 * {@code Main → Config → Server / ConsoleFrame → Devices / Auth / Json}。</p>
 *
 * <p>主要方法概览：</p>
 * <ul>
 *   <li>{@code main(String[] args)}：总入口，负责分支调度；</li>
 *   <li>{@code runHeadless(...)}：无界面模式，直接启动服务器并常驻；</li>
 *   <li>{@code printBanner()} / {@code printAdminPassword(...)} / {@code printHelp()}：
 *       控制台输出；</li>
 *   <li>{@link Args}：内部类，专门解析命令行参数。</li>
 * </ul>
 *
 * <p>与其他文件的关系：读取 {@link Config} 的默认值与路径工具；创建
 * {@code ConsoleFrame}（图形界面）或 {@code Server}（HTTP 服务）；二维码输出依赖
 * {@code QrCode} 与第三方 ZXing 库。</p>
 */

// GraphicsEnvironment 用来判断当前环境是否支持图形界面（例如服务器上通常无图形环境）。
import java.awt.GraphicsEnvironment;
// BufferedImage 是内存中的图片对象，这里用于接收生成的二维码图片。
import java.awt.image.BufferedImage;
// IOException 是受检异常，创建 Server 时可能因端口占用等原因抛出。
import java.io.IOException;
// Files 用于判断共享目录是否存在（isDirectory）。
import java.nio.file.Files;
// Path 是 NIO 的路径类型，表示共享目录、项目目录等位置。
import java.nio.file.Path;
// CountDownLatch 是一个同步工具：调用 await() 会让当前线程一直等待，
// 这里借助它让无界面模式的主线程常驻，直到进程被 Ctrl+C 结束。
import java.util.concurrent.CountDownLatch;
// JOptionPane 用于弹出简单的 Swing 对话框（错误提示）。
import javax.swing.JOptionPane;
// SwingUtilities.invokeLater 把任务提交到 Swing 的事件分发线程（EDT）执行。
import javax.swing.SwingUtilities;

/**
 * 启动入口。
 * =====================================
 * Java 版的启动顺序：
 *   1. 解析命令行参数
 *   2. 确定共享目录（默认项目下的“共享目录”）
 *   3. 启动 HTTP 文件服务器
 *   4. 弹出 Swing 管理控制台窗口（实时资源监控 + 设备管理）
 * <p>
 * 常用命令：
 *   java -cp "build\classes;lib\*" Main
 *   java -cp "build\classes;lib\*" Main --dir "E:\"
 *   java -cp "build\classes;lib\*" Main --port 8081 --limit 2000
 *   java -cp "build\classes;lib\*" Main --headless      （无界面，适合服务器）
 *   java -cp "build\classes;lib\*" Main --no-reset-admin
 *
 * <p>本类只包含静态方法，不需要创建对象；构造器使用默认的私有化效果即可
 * （实际上编译器会生成一个隐式 public 构造器，但项目约定从不 new Main()）。</p>
 */
public class Main {

    /**
     * 程序总入口。
     *
     * <p>JVM 启动时会查找 {@code public static void main(String[] args)}，
     * 并把命令行参数按空格切分后放进 args 数组（带空格的参数需要用引号包裹）。</p>
     *
     * @param args 命令行参数，例如 {@code --port 8081 --dir "D:\\资料"}；
     *             可以为空数组，但不能为 null（JVM 会保证传入非 null）
     */
    public static void main(String[] args) {
        // 第一步：把原始字符串数组解析成结构化的 Args 对象，后续直接读字段即可。
        Args a = Args.parse(args);
        // 帮助优先：只要出现 --help 就打印用法并结束，不再启动任何服务。
        if (a.help) {
            printHelp();
            return;
        }
        // 版本查询同理：打印一行版本号后直接返回。
        if (a.version) {
            System.out.println("Local File Server (Java) V" + Config.VERSION);
            return;
        }

        // 第二步：定位项目根目录（包含 web 子目录的位置）。
        Path projectDir = Config.findProjectDir();
        // shareRoot 先声明、后赋值；编译器要求所有分支都赋值后才能使用。
        Path shareRoot;
        try {
            // 用户显式指定了 --dir，且不是空白字符串。
            if (a.dir != null && !a.dir.isBlank()) {
                // 把用户输入转成绝对、规范化路径。
                shareRoot = Path.of(a.dir).toAbsolutePath().normalize();
                // 共享目录必须真实存在且是目录，否则给出错误并退出。
                if (!Files.isDirectory(shareRoot)) {
                    System.err.println("错误：共享目录不存在 -> " + shareRoot);
                    // System.exit(1) 表示“非正常退出”，1 是自定义的错误码。
                    System.exit(1);
                    // 这行 return 在正常运行时执行不到（exit 已终止 JVM），
                    // 写在这里是为了让编译器明确知道此分支不会继续往下走。
                    return;
                }
            } else {
                // 未指定 --dir：使用项目下的“共享目录”，不存在时自动创建。
                shareRoot = Config.prepareDefaultShareRoot(projectDir);
            }
        } catch (Exception e) {
            // 捕获路径非法、权限不足、磁盘写入失败等所有异常，统一给出友好提示。
            System.err.println("错误：无法准备共享目录：" + e.getMessage());
            System.exit(1);
            return;
        }

        // 第三步：决定运行模式。
        // a.headless 来自 --headless；GraphicsEnvironment.isHeadless() 用于检测
        // 当前系统是否根本没有图形环境（例如纯命令行 Linux 服务器）。
        boolean headless = a.headless || GraphicsEnvironment.isHeadless();
        if (headless) {
            // 无界面模式：没有窗口，只能通过控制台日志观察运行状态。
            runHeadless(projectDir, shareRoot, a);
            return;
        }

        // 第四步：有界面模式。
        // lambda 表达式只能捕获“事实上的 final”局部变量，shareRoot 后面不会再改，
        // 但为了明确表达这一点，这里复制到一个 final 局部变量 root 中。
        final Path root = shareRoot;
        // invokeLater 把创建窗口的任务排到 Swing 的事件分发线程（EDT）。
        // Swing 规定所有界面组件都必须在 EDT 上创建和修改，否则可能出现界面错乱。
        SwingUtilities.invokeLater(() -> {
            try {
                // 创建管理控制台窗口；构造器内部会启动 Server、设备监控等。
                // !a.noQr 把“关闭二维码”的否定参数转换成“启用二维码”的正向参数。
                ConsoleFrame frame = new ConsoleFrame(projectDir, root, a.port, a.host,
                        a.limitKbps, a.noResetAdmin, !a.noQr);
                // setVisible(true) 才会真正显示窗口并进入事件循环。
                frame.setVisible(true);
            } catch (Throwable t) {
                // Throwable 比 Exception 更宽，连 OutOfMemoryError 等 Error 也能兜住，
                // 目的是尽量保证“界面起不来时还能退回无界面模式”。
                t.printStackTrace();
                try {
                    // 弹出一个错误对话框，告诉用户界面启动失败。
                    JOptionPane.showMessageDialog(null,
                            "管理控制台启动失败：\n" + t.getMessage()
                                    + "\n\n将尝试无界面模式。",
                            "启动失败", JOptionPane.ERROR_MESSAGE);
                } catch (Exception ignored) {
                    // 无图形环境时直接走无界面模式
                    // 连对话框都弹不出来（例如没有 DISPLAY），忽略并继续降级。
                }
                // 降级方案：用无界面模式继续提供服务，避免整个程序退出。
                runHeadless(projectDir, root, a);
            }
        });
    }

    // ------------------------------------------------------------------
    // 无界面模式
    // ------------------------------------------------------------------

    /**
     * 无界面模式：启动服务器并让进程常驻，直到用户按 Ctrl+C 或系统终止进程。
     *
     * <p>该方法不会正常返回；只有端口被占用等启动失败时才会通过 System.exit 退出。</p>
     *
     * @param projectDir 项目根目录，用于定位二维码输出位置
     * @param shareRoot  共享根目录
     * @param a          已解析的命令行参数
     */
    private static void runHeadless(Path projectDir, Path shareRoot, Args a) {
        // 打印启动横幅（版本、Java 版本等）。
        printBanner();
        // 根据参数创建配置；注意两个否定参数在这里被取反成正向开关。
        Config config = Config.create(projectDir, shareRoot, a.port, a.host,
                a.limitKbps, !a.noResetAdmin, !a.noQr);
        Server server;
        try {
            // Main::log 是“方法引用”，等价于 message -> Main.log(message)，
            // 把日志输出函数作为参数传给 Server，方便以后替换成图形界面日志。
            server = new Server(config, Main::log);
        } catch (IOException e) {
            // 构造 Server 失败通常是端口已被占用。
            System.err.println("启动失败：" + e.getMessage());
            System.err.println("端口可能被占用，请换一个端口：--port 8081");
            System.exit(1);
            return;
        }
        // try-with-resources 的括号里可以直接写一个已存在的变量（Java 9 起支持），
        // 要求它是“事实上的 final”。代码块结束时自动调用 server.close()。
        try (server) {
            // 真正开始监听端口、接收 HTTP 请求。
            server.start();

            System.out.println();
            System.out.println("  共享根目录: " + shareRoot);
            System.out.println("  本机访问:   " + server.localUrl());
            System.out.println("  手机访问:   " + server.baseUrl());
            System.out.println("  局域网 IP:  " + Config.getLanIp() + ":" + server.port());
            // 只有启用了限速才显示这一行，避免无关信息。
            if (config.maxBandwidthKbps > 0) {
                System.out.println("  限速:       " + config.maxBandwidthKbps + " KB/s");
            }

            // initialAdminPassword() 只有在本次启动生成了新密码时才非 null。
            String adminPassword = server.initialAdminPassword();
            if (adminPassword != null) {
                printAdminPassword(adminPassword);
            } else {
                System.out.println();
                System.out.println("  提示：admin 账户沿用已设置的密码（--no-reset-admin）");
            }

            // 二维码开关打开时才生成图片；关闭时完全跳过，连 ZXing 都不会加载。
            if (config.qrEnabled) {
                // render 返回 null 表示没有找到 ZXing 库。
                BufferedImage qrImage = QrCode.render(server.qrLoginUrl(), 512);
                if (qrImage != null) {
                    // 二维码文件固定输出到项目根目录下的 qr.png。
                    Path qrPath = projectDir.resolve("qr.png");
                    // savePng 返回是否保存成功，成功才打印路径。
                    if (QrCode.savePng(qrImage, qrPath)) {
                        System.out.println();
                        System.out.println("  二维码已生成: " + qrPath);
                        System.out.println("  扫码地址:     " + server.qrLoginUrl());
                        System.out.println("  （手机扫码后无需输入用户名/密码）");
                    }
                } else {
                    System.out.println("  警告：未找到 ZXing 库，无法生成二维码；请检查 lib/zxing-core-*.jar");
                }
            }

            System.out.println();
            // String.repeat(62) 把“=”重复 62 次，生成一条分隔线。
            System.out.println("  " + "=".repeat(62));
            System.out.println("  按 Ctrl+C 停止服务（会自动保存服务时长）");
            System.out.println();

            // 注册 JVM 关闭钩子：当用户按 Ctrl+C 或进程被正常终止时，
            // JVM 会在退出前另起一个线程执行这里的代码，用来保存服务时长并停止服务。
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println("\n  正在保存服务时长并停止服务...");
                server.stop();
                System.out.println("  服务已停止");
            }, "shutdown-hook"));

            try {
                // CountDownLatch 的计数器初始为 1，但本程序从不调用 countDown()，
                // 因此 await() 会一直阻塞，从而让 main 线程保持存活、服务器持续运行。
                // 这是“无界面常驻”最简洁的写法之一。
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                // 如果主线程在等待时被其他线程中断，会抛出该受检异常。
                // 这里重新设置中断标志，把“被中断”的状态传递给上层，而不是悄悄吞掉。
                Thread.currentThread().interrupt();
            }
        }
    }

    // ------------------------------------------------------------------
    // 控制台输出
    // ------------------------------------------------------------------

    /** 打印启动横幅：程序名称、版本号以及当前 Java 运行时版本。 */
    private static void printBanner() {
        // 先输出一个空行，让横幅和终端里之前的命令隔开。
        System.out.println();
        System.out.println("  ==============================================================");
        System.out.println("   局域网文件共享服务  -  Java 管理控制台版");
        // System.getProperty("java.version") 读取当前 JVM 的版本号，如 21.0.2。
        System.out.println("   Local File Server  V" + Config.VERSION
                + "  -  Java " + System.getProperty("java.version"));
        System.out.println("  ==============================================================");
    }

    /**
     * 打印管理员初始密码及安全提示。
     *
     * @param password 本次启动随机生成的 admin 初始密码
     */
    private static void printAdminPassword(String password) {
        System.out.println();
        System.out.println("  --------------------------------------------------------------");
        System.out.println("  管理员账户初始密码（本次启动随机生成）");
        System.out.println("  --------------------------------------------------------------");
        System.out.println("  账号：admin");
        System.out.println("  密码：" + password);
        System.out.println();
        System.out.println("  警告：请立即记录！首次登录后将强制修改密码。");
        System.out.println("  提示：管理控制台窗口里也能随时查看/复制该密码。");
        System.out.println("  --------------------------------------------------------------");
    }

    /**
     * 简单的日志输出函数，作为方法引用传给 Server。
     *
     * @param message 要输出的日志文本
     */
    private static void log(String message) {
        // 统一加两个空格缩进，让日志在控制台里更容易阅读。
        System.out.println("  " + message);
    }

    /** 打印命令行帮助：用法、全部选项和两个示例。 */
    private static void printHelp() {
        // 文本块里写模板，%s 是占位符；末尾调用 formatted(...) 把版本号填进去。
        // formatted 是 String 的实例方法（Java 15 起），作用类似 String.format。
        // 注意文本块中的反斜杠仍然需要写成“\\”，才能在输出里得到一个“\”。
        System.out.println(("""
            Local File Server (Java) V%s

                用法：
                  java -cp "build\\classes;lib\\*" Main [选项]

                选项：
                  --dir <路径>        共享目录（默认项目下的“共享目录”）
                  --port <端口>       监听端口（默认 8080）
                  --host <地址>       监听地址（默认 0.0.0.0，仅本机测试可用 127.0.0.1）
                  --limit <KB/s>      全局限速，0 表示不限速（默认 0）
                  --no-reset-admin    保留上次设置的 admin 密码
                  --no-qr             关闭二维码登录
                  --headless          不弹出管理控制台（无界面模式）
                  --help              显示本帮助
                  --version           显示版本

                示例：
                  启动管理控制台并共享 E 盘：
                    java -cp "build\\classes;lib\\*" Main --dir "E:\\"

                  无界面运行在 8081 端口：
                    java -cp "build\\classes;lib\\*" Main --headless --dir "D:\\资料" --port 8081

                提示：Windows 下推荐直接双击“启动共享服务.bat”。
                """).formatted(Config.VERSION));
    }

    // ------------------------------------------------------------------
    // 参数解析
    // ------------------------------------------------------------------

    /**
     * 命令行参数解析结果。
     *
     * <p>这是 Main 的私有静态内部类：只服务于 Main，外部不可见。使用内部类可以把
     * “解析参数”和“使用参数”放在同一个文件里，减少小项目的文件数量。</p>
     */
    private static final class Args {
        /** 监听端口，默认 8080。 */
        int port = Config.DEFAULT_PORT;
        /** 监听地址，默认 0.0.0.0。 */
        String host = Config.DEFAULT_HOST;
        /** 共享目录；null 表示用户没有指定，使用默认目录。 */
        String dir;
        /** 限速值（KB/s），0 表示不限速。 */
        int limitKbps;
        /** 是否保留上次的 admin 密码；对应 --no-reset-admin。 */
        boolean noResetAdmin;
        /** 是否关闭二维码登录；对应 --no-qr。 */
        boolean noQr;
        /** 是否强制无界面运行；对应 --headless 或 --no-gui。 */
        boolean headless;
        /** 是否只显示帮助；对应 --help、-h、/?。 */
        boolean help;
        /** 是否只显示版本；对应 --version。 */
        boolean version;

        /**
         * 逐项解析命令行参数。
         *
         * @param args JVM 传入的原始参数数组
         * @return 解析后的 Args 对象；无法识别的参数会被打印警告并忽略
         */
        static Args parse(String[] args) {
            Args a = new Args();
            // 普通 for 循环：i 是当前参数下标，每次处理一个参数。
            // 循环终止条件是 i >= args.length，即所有参数都处理完。
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                // 对字符串使用 switch（Java 7 起支持），根据参数名选择分支。
                // 这里的“->”是 switch 的箭头语法（Java 14 起），每个分支自带
                // 隐式 break，不会像老式 case 那样“穿透”到下一个分支。
                switch (arg) {
                    case "--port" -> {
                        // 带值的参数必须保证后面还有元素，否则会数组越界。
                        if (i + 1 < args.length) {
                            // ++i 是“先自增再使用”：i 先指向下一个参数，
                            // 然后把这个参数的值传给 parseInt。
                            // 这样外层循环下一轮就会跳过已经消费掉的值。
                            a.port = parseInt(args[++i], Config.DEFAULT_PORT);
                        }
                    }
                    case "--host" -> {
                        // 同样要确认后面还有参数，否则忽略这个选项。
                        if (i + 1 < args.length) {
                            // 监听地址原样保存，例如 0.0.0.0 或 127.0.0.1。
                            a.host = args[++i];
                        }
                    }
                    case "--dir", "-d" -> {
                        // 一个 case 可以写多个标签，表示这几种写法等价。
                        if (i + 1 < args.length) {
                            // 共享目录先保存为字符串，稍后再转成 Path 并校验。
                            a.dir = args[++i];
                        }
                    }
                    case "--limit" -> {
                        // 同样要求后面有值；没有值时保持默认的 0（不限速）。
                        if (i + 1 < args.length) {
                            // 解析失败时回退到 0；再用 Math.max 防止负数。
                            a.limitKbps = Math.max(0, parseInt(args[++i], 0));
                        }
                    }
                    // 以下都是“开关型”参数：出现即置 true，不需要附加值。
                    case "--no-reset-admin" -> a.noResetAdmin = true;
                    case "--no-qr" -> a.noQr = true;
                    // 两种写法等价，都表示无界面运行。
                    case "--headless", "--no-gui" -> a.headless = true;
                    // 三种常见的帮助写法都接受。
                    case "--help", "-h", "/?" -> a.help = true;
                    case "--version" -> a.version = true;
                    // default 处理所有不认识的参数：只提示，不中断启动。
                    default -> System.err.println("忽略未知参数：" + arg);
                }
            }
            return a;
        }

        /**
         * 把字符串转成整数，失败时返回备用值。
         *
         * <p>这样设计可以避免用户输入错误参数时程序直接崩溃。</p>
         *
         * @param text     待解析文本
         * @param fallback 解析失败时使用的默认值
         * @return 解析结果或 fallback
         */
        static int parseInt(String text, int fallback) {
            try {
                // trim() 去掉首尾空白；Integer.parseInt 只接受十进制整数。
                return Integer.parseInt(text.trim());
            } catch (Exception e) {
                // 非数字、超出 int 范围、text 为 null 等情况都回退到默认值。
                return fallback;
            }
        }
    }
}


