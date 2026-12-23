/*
 * 文件：ConsoleFrame.java（Swing 图形管理控制台）
 * ================================================
 *
 * <p>作用：本文件实现“局域网文件共享”Java 版的图形管理界面。程序启动后，
 * Main 会在 Swing 事件分发线程（EDT）中创建本窗口；用户可以在这里查看
 * CPU、内存、网络、磁盘等实时指标，管理已连接设备，展示扫码登录二维码，
 * 查看或重置 admin 初始密码，以及修改共享目录、端口和限速。</p>
 *
 * <p>项目中的位置：本文件位于项目根目录（默认包），是整个项目中代码量最大的
 * 文件，属于“表现层”。它不直接处理 HTTP 请求，而是调用 Server、Monitor、
 * Devices、QrCode、Auth 等类完成真正的业务，再把结果显示到 Swing 组件上。</p>
 *
 * <p>主要类与方法概览：</p>
 * <ul>
 *   <li>ConsoleFrame：主窗口，继承 JFrame；</li>
 *   <li>buildHeader() / buildLeftPanel() / buildQuickPanel() /
 *       buildDevicePanel() / buildLogPanel()：把界面拆成头部、左侧资源区、
 *       二维码区、设备表格和底部日志五块分别搭建；</li>
 *   <li>startServer() / stopServer() / restartServer()：服务生命周期；</li>
 *   <li>refreshAll()：由 Swing Timer 每秒调用一次，刷新所有指标；</li>
 *   <li>log(String)：线程安全的日志入口，把日志切换到 EDT 后追加；</li>
 *   <li>DeviceTableModel / DeviceCellRenderer：设备表格的数据模型与渲染器；</li>
 *   <li>MetricCard / Sparkline：资源指标卡片与迷你折线图。</li>
 * </ul>
 *
 * <p>与其他文件的关系：</p>
 * <ul>
 *   <li>Main：解析命令行参数并创建本窗口；</li>
 *   <li>Config：提供版本号、监听地址、共享目录、限速、二维码开关等配置；</li>
 *   <li>Server：真正的 HTTP 服务；本窗口通过它的 devices、auth.sessions、
 *       qr、usage 等字段读取状态；</li>
 *   <li>Monitor：采集 CPU、内存、网络、磁盘、线程等数据；</li>
 *   <li>Devices：设备记录与状态枚举；</li>
 *   <li>QrCode：把扫码登录 URL 画成二维码图片；</li>
 *   <li>Auth：会话管理与 formatDuration(...) 时长格式化。</li>
 * </ul>
 *
 * <p>线程模型（重要）：Swing 组件只能在 EDT 中访问。本类绝大多数方法都只在
 * EDT 中执行：构造器由 Main 通过 SwingUtilities.invokeLater 调用，按钮回调、
 * 鼠标回调、Timer 回调也都由 EDT 派发。唯一的例外是 log(String)：HTTP 工作
 * 线程也会调用它，因此它先用 SwingUtilities.isEventDispatchThread() 判断，
 * 若不在 EDT 就用 SwingUtilities.invokeLater(...) 把追加日志的动作投递回
 * EDT。也正因为如此，本类中普通的界面字段不需要 volatile 或 synchronized。</p>
 *
 * <p>阅读建议：先看构造器和 buildUi() 了解窗口结构，再看 refreshAll() 了解
 * 数据如何流入界面，最后看设备操作与设置对话框。</p>
 */

// ======================================================================
// 导入区：java.awt 负责“画”和“布局”，javax.swing 负责“控件”。
// 在 Java 中，import 只是给类起一个短名字，不会把代码复制进来，也不会
// 产生运行时开销。下面按“基础绘图、事件、文件、集合、Swing 控件”分组。
// ======================================================================
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
// Desktop 让我们调用操作系统默认浏览器打开网址；
// 不是所有平台都支持，所以后面会先用 isDesktopSupported() 判断。
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Toolkit;
// StringSelection 是剪贴板内容的“字符串包装”，配合系统剪贴板使用。
import java.awt.datatransfer.StringSelection;
// MouseAdapter 是鼠标监听器的适配器类：它把 MouseListener 的 5 个
// 方法都实现成空方法，我们只需重写关心的那一个，避免写一堆空方法。
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
// WindowAdapter 同理，只重写 windowClosing，处理“点击窗口右上角关闭”。
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
// Path2D 用“路径”描述任意折线/多边形；折线图用它的 lineTo 连点。
import java.awt.geom.Path2D;
// BufferedImage 是内存中的位图，二维码先画到它上面，再显示或存成 PNG。
import java.awt.image.BufferedImage;
import java.io.File;
// IOException 是受检异常：启动 HTTP 服务失败（如端口被占用）时必须处理。
import java.io.IOException;
// URI 表示统一资源标识符；打开浏览器时 Desktop.browse 需要它。
import java.net.URI;
// Files 是 NIO 的文件工具类：这里用 isDirectory 判断路径是否为目录。
import java.nio.file.Files;
// Path 是 NIO 的路径抽象，比老的 java.io.File 更好用；
// resolve(...) 可以拼接路径，normalize() 可以去掉多余的 . 和 ..。
import java.nio.file.Path;
// SimpleDateFormat 负责把 Date 格式化成 “HH:mm:ss” 等人类可读文本。
// 注意：它不是线程安全的，所以本类每次使用时都新建一个局部对象。
import java.text.SimpleDateFormat;
// ArrayDeque 是“数组实现的双端队列”，这里当作保存最近 60 个采样值的
// 环形缓冲区：从尾部加入，从头部删除，效率都是 O(1)。
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
// Deque 是“双端队列”接口，声明变量时用接口类型，便于以后替换实现。
import java.util.Deque;
// HashSet 基于哈希表，判断“某个字体名是否存在”的平均时间是 O(1)。
import java.util.HashSet;
// List 是有序、可重复的集合接口；List.of(...) 可创建只读的小列表。
import java.util.List;
// Locale.ROOT 表示“与地区无关”的格式，避免小数点变成逗号等本地化差异。
import java.util.Locale;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
// SwingUtilities 提供 EDT 工具：isEventDispatchThread / invokeLater。
import javax.swing.SwingUtilities;
// javax.swing.Timer 是 Swing 的定时器：到点后在 EDT 上触发 ActionListener，
// 因此可以直接安全地修改界面（不要和 java.util.Timer 混淆）。
import javax.swing.Timer;
// UIManager 管理“外观（Look and Feel）”和全局默认颜色/字体。
import javax.swing.UIManager;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
// AbstractTableModel 是表格数据模型的基类，已帮我们实现监听器管理，
// 子类只需提供行数、列数和单元格值。
import javax.swing.table.AbstractTableModel;
// DefaultTableCellRenderer 是默认单元格渲染器：本质是一个可复用的 JLabel，
// 表格每次绘制单元格时调用它，把“数据”转换成“怎么画”。
import javax.swing.table.DefaultTableCellRenderer;
// JTableHeader 是表头组件，可单独设置字体、背景和渲染器。
import javax.swing.table.JTableHeader;

/**
 * 管理控制台（Java 版新增）
 * ========================
 * 项目启动后弹出的 Swing 窗口，提供一个“看得见”的管理界面：
 *   - 实时资源：CPU、内存、项目网络吞吐、共享盘空间、线程/JVM/运行时长
 *   - 设备管理：设备名、IP、MAC、状态、用户、流量、请求数、最后活动
 *   - 操作：暂停/恢复、禁用/启用、断开连接、移除离线设备
 *   - 扫码登录：显示/刷新/保存/放大二维码，查看扫码地址
 *   - 管理员：查看/复制初始密码，必要时一键重置
 *   - 服务设置：更换共享目录、端口、限速并重启
 *
 * 所有 UI 刷新都在 Swing 事件分发线程（EDT）中完成；
 * HTTP 线程只把日志通过 SwingUtilities.invokeLater 投递过来。
 *
 * <p>继承关系：JFrame 是顶层窗口（带标题栏、最小化/关闭按钮），
 * 本类通过 super(...) 把窗口标题交给父类构造器。类被声明为 final，
 * 表示不打算被继承；内部类也都是 static final，只是借用外部类的
 * 静态常量和静态方法，不会隐式持有 ConsoleFrame 实例。</p>
 *
 * <p>职责边界：本类只负责“显示”和“把用户操作转成对 Server 的调用”。
 * 端口监听、会话校验、文件传输等都在 Server/Auth 中完成，避免界面
 * 线程被耗时 I/O 阻塞。</p>
 *
 * <p>字段分组：静态常量（颜色、字体）→ 构造参数 → 运行状态 → 界面控件
 * → 内部类使用的模型/Timer。除 log(String) 外，所有可变字段都只在
 * EDT 中读写。</p>
 *
 * <p>关于 {@code @Override}：它告诉编译器“下面的方法是在重写父类或接口
 * 的方法”。如果方法名或参数写错，编译器会立即报错，而不是悄悄变成一个
 * 新方法。本文件在重写 JFrame.setVisible、MouseAdapter 的鼠标方法、
 * TableCellRenderer 的绘制方法等处都使用了它。</p>
 */
public final class ConsoleFrame extends JFrame {

    // 配色（与网页端保持同一套深色玻璃拟态风格）
    /** 窗口最底层背景色（深蓝黑，RGB 15/23/42）；所有透明面板最终都会露出它。 */
    private static final Color BG = new Color(15, 23, 42);
    /** 头部、日志区等“大面板”的背景色，比 BG 稍亮，用于区分层次。 */
    private static final Color PANEL = new Color(23, 33, 56);
    /** 卡片、表格、对话框内容的背景色，是三层背景中最亮的一层。 */
    private static final Color CARD = new Color(30, 41, 59);
    /** 边框和分隔线颜色；深色主题下用低对比度灰蓝，避免线条太刺眼。 */
    private static final Color BORDER = new Color(51, 65, 85);
    /** 主要文字颜色（接近白色），用于标题、数值和正文。 */
    private static final Color TEXT = new Color(226, 232, 240);
    /** 次要文字颜色（灰色），用于说明、提示、表头和单位。 */
    private static final Color DIM = new Color(148, 163, 184);
    /** 主强调色（靛蓝），用于主按钮边框、网络曲线等需要突出的元素。 */
    private static final Color ACCENT = new Color(99, 102, 241);
    /** 青色：CPU 曲线、扫码链接文字等。 */
    private static final Color CYAN = new Color(34, 211, 238);
    /** 绿色：内存曲线、运行中状态、在线设备。 */
    private static final Color GREEN = new Color(52, 211, 153);
    /** 红色：错误、已停止、禁用状态。 */
    private static final Color RED = new Color(248, 113, 113);
    /** 黄色：警告、暂停状态、共享盘曲线、admin 密码文字。 */
    private static final Color YELLOW = new Color(251, 191, 36);
    /** 表格斑马纹的奇数行背景色，比 CARD 略暗，便于横向读数。 */
    private static final Color TABLE_ALT = new Color(25, 35, 56);

    /** 常规界面字体：13 像素、普通字重；字体族由 pickUiFamily() 在运行时挑选。 */
    private static final Font UI_FONT = new Font(pickUiFamily(), Font.PLAIN, 13);
    /** 加粗界面字体：由 UI_FONT 派生，只改字重，不重新选择字体族。 */
    private static final Font UI_FONT_BOLD = UI_FONT.deriveFont(Font.BOLD);
    /** 等宽字体：用于网址、密码、设备详情等需要对齐的文本。 */
    private static final Font MONO = new Font(pickMonoFamily(), Font.PLAIN, 13);

    /**
     * 选择一款确定存在、且能显示中文的界面字体。
     * 直接写死 "Microsoft YaHei UI" 时，若系统没有该字体会回退到不含中文字形的
     * 字体，界面上就会出现“方框里带问号”的未知字符。
     *
     * @return 一个可用的中文字体族名称；全部候选都不存在时返回 Font.DIALOG
     */
    private static String pickUiFamily() {
        // GraphicsEnvironment 代表当前图形环境，getAvailableFontFamilyNames
        // 返回系统已安装字体的“族名”数组；传入 Locale.CHINA 表示按中文区域
        // 取名称。List.of(...) 把数组包装成只读 List，HashSet 再去重并
        // 提供 O(1) 的 contains 查询。Set<String> 是泛型，限定只装字符串。
        Set<String> available = new HashSet<>(List.of(
                GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getAvailableFontFamilyNames(Locale.CHINA)));
        // 增强 for 遍历候选字体列表：从最希望使用的中文字体开始，
        // 一旦命中就立刻 return，后面的候选不再检查；列表遍历完仍未命中
        // 才执行循环外的兜底返回。
        for (String family : List.of("Microsoft YaHei UI", "Microsoft YaHei", "微软雅黑",
                "Noto Sans CJK SC", "Source Han Sans SC", "PingFang SC",
                "WenQuanYi Micro Hei", "SimHei", "SimSun")) {
            // 判断当前候选字体是否真的安装：contains 返回 true 就选中它，
            // 返回 false 则继续下一轮循环。
            if (available.contains(family)) {
                return family;
            }
        }
        // 所有候选中文字体都不存在时，退回 Java 的逻辑字体 Dialog；
        // 逻辑字体由 JRE 映射到平台字体，至少不会让程序因缺字体而崩溃。
        return Font.DIALOG;
    }

    /**
     * 选择一款等宽字体，用于 URL、密码和设备详情。
     *
     * <p>等宽字体的每个字符占同样宽度，ASCII 表格和密码更容易对齐。
     * 若系统没有列出的等宽字体，就退回界面字体，保证中文仍能显示。</p>
     *
     * @return 一个可用的字体族名称，绝不会返回 null
     */
    private static String pickMonoFamily() {
        // 与 pickUiFamily 相同：先取得系统字体名集合，再做常数时间查找。
        Set<String> available = new HashSet<>(List.of(
                GraphicsEnvironment.getLocalGraphicsEnvironment()
                        .getAvailableFontFamilyNames(Locale.CHINA)));
        // 按优先级遍历等宽候选：Cascadia Mono（Win10 新版终端字体）→
        // Consolas（Windows 自带）→ Courier New（几乎所有平台都有）。
        // 找到第一个已安装的就返回，结束循环。
        for (String family : List.of("Cascadia Mono", "Consolas", "Courier New")) {
            // 命中候选字体：直接返回该族名，后续候选不再检查。
            if (available.contains(family)) {
                return family;
            }
        }
        // 没有任何等宽字体时退回界面字体：虽然不是等宽，但中文可正常显示，
        // 总比出现方框或乱码好。
        return pickUiFamily();
    }

    /** 项目根目录（构造后不变）；二维码图片会写到 projectDir/qr.png。 */
    private final Path projectDir;
    /** 启动参数是否“不要重置 admin 密码”：true 时沿用上次密码，不生成新密码。 */
    private final boolean noResetAdmin;
    /** 是否启用扫码免密登录；由启动参数 --no-qr 取反得到，构造后不变。 */
    private final boolean qrEnabled;

    // 以下四个运行参数只在 EDT 中读写；重启时先停服务，再修改它们。
    /** 当前共享根目录；用户可在“服务设置”里更换，重启服务后生效。 */
    private Path shareRoot;
    /** 当前监听端口（1~65535）；0 表示让操作系统自动分配。字段默认 0，构造器赋值。 */
    private int port;
    /** 当前监听地址字符串；0.0.0.0 表示监听本机所有网卡。 */
    private String host;
    /** 每个连接的限速值，单位 KB/s；默认 0 表示不限速。 */
    private int limitKbps;

    // 以下运行状态字段也只在 EDT 中读写（HTTP 线程只通过 log 回调接触界面）。
    /**
     * 当前正在运行的 Server；停止服务后置为 null。
     * <p>本类内部只会在 EDT 中读写它，因此不需要 volatile；HTTP 线程不会
     * 直接修改它，只会通过 log 回调间接与界面交互。server() 把该字段暴露
     * 给外部读取，调用方也应尽量在 EDT 中使用。</p>
     */
    private Server server;
    /** 资源采样器；服务停止后对象仍保留，用 setServer(null) 让它清零。 */
    private Monitor monitor;
    /** 当前局域网访问地址（以 / 结尾）；服务未启动时为空字符串。 */
    private String baseUrl = "";
    /** 最近一次探测到的局域网 IPv4 地址；探测失败时保留回环地址。 */
    private String lanIp = "127.0.0.1";
    /** 本次启动生成的 admin 初始密码；null 表示沿用旧密码或服务未启动。 */
    private String adminPassword;
    /** 当前二维码位图（约 300×300）；null 表示未生成或扫码登录已关闭。 */
    private BufferedImage qrImage;
    /** 所有网卡的一行摘要，显示在“运行状态”文本里；没有网卡时为空串。 */
    private String networkSummary = "";
    /** 网卡详情的 HTML 片段，作为 ipLabel 的鼠标悬停提示。 */
    private String networkTooltip = "";

    // 以下 Swing 控件全部在 buildUi() 中创建；构造完成前它们的值都是 null。
    /** 头部状态文字：“启动中... / 运行中 / 已停止”，颜色随状态变化。 */
    private JLabel statusLabel;
    /** 头部“访问地址”标签；点击可调用系统浏览器打开网页。 */
    private JLabel urlLabel;
    /** 头部“共享目录”标签；点击可打开更换目录对话框。 */
    private JLabel rootLabel;
    /** 头部“局域网 / 监听”标签；悬停可看到完整网卡列表。 */
    private JLabel ipLabel;
    /** 头部“服务时长”标签；显示本次运行时长和累计时长。 */
    private JLabel usageLabel;
    /** 二维码下方的扫码 URL（只读文本框，便于用户选中复制）。 */
    private JTextField qrUrlLabel;
    /** 显示二维码缩略图的标签（156×156）；无码时显示提示文字。 */
    private JLabel qrImageLabel;
    /** 显示 admin 初始密码的只读文本框；密码只在本机界面出现。 */
    private JTextField adminPwdField;
    /** “复制”管理员密码按钮；服务未启动或没有新密码时禁用。 */
    private JButton copyAdminBtn;
    /** “重置”管理员密码按钮；服务运行时可用。 */
    private JButton resetAdminBtn;
    /** 头部“停止服务 / 启动服务”切换按钮。 */
    private JButton startStopBtn;
    /** 设备操作“暂停 / 恢复”按钮；未选中设备或设备被禁用时禁用。 */
    private JButton pauseBtn;
    /** 设备操作“禁用 / 启用”按钮；未选中设备时禁用。 */
    private JButton disableBtn;
    /** 设备操作“断开”按钮；仅当选中设备有登录用户时可用。 */
    private JButton disconnectBtn;
    /** “清理离线”按钮；没有任何设备记录时禁用。 */
    private JButton removeOfflineBtn;

    // 以下指标卡、表格和分栏面板同样由 buildUi() 创建，初始都是 null。
    /** CPU 指标卡片：系统占用、进程占用和最近 60 秒曲线。 */
    private MetricCard cpuCard;
    /** 内存指标卡片：已用/总量、JVM 堆和最近 60 秒曲线。 */
    private MetricCard memCard;
    /** 网络吞吐卡片：下载/上传速率、累计流量和最近 60 秒曲线。 */
    private MetricCard netCard;
    /** 共享盘卡片：剩余空间、总量、使用率和最近 60 秒曲线。 */
    private MetricCard diskCard;
    /** 左侧“运行状态”多行文本：会话、设备、线程、JVM、运行时长、网卡。 */
    private JTextArea infoArea;
    /** 底部日志文本区域；只读，最多保留约 500 行。 */
    private JTextArea logArea;
    /** 设备表格的数据模型：把 Devices.Device 列表转换成 9 列表格。 */
    private DeviceTableModel tableModel;
    /** 设备表格组件；支持单击选中、双击详情和右键菜单。 */
    private JTable deviceTable;
    /** 左右分栏（资源区 / 设备区）的分隔条；窗口显示后位置设为 470。 */
    private JSplitPane horizontalSplit;
    /** 上下分栏（主区域 / 日志区）的分隔条。 */
    private JSplitPane verticalSplit;
    /** 底部日志面板；用于计算上下分栏的初始位置。 */
    private JPanel logPanel;
    /** 每 1000ms 触发一次 refreshAll 的 Swing Timer；窗口关闭时停止。 */
    private Timer refreshTimer;
    /** 当前日志区行数（默认 0）；超过 500 时删除最旧的一行，防止内存无限增长。 */
    private int logLines;

    /**
     * 创建管理控制台并立即启动服务。
     *
     * <p>构造顺序：设置窗口标题 → 保存参数 → 应用主题 → 搭建界面 →
     * 启动 HTTP 服务 → 启动 1 秒刷新定时器 → 注册关闭确认。因为构造器
     * 会创建 Server 并占用端口，所以必须在 EDT 中调用（Main 已用
     * SwingUtilities.invokeLater 包了一层）。</p>
     *
     * @param projectDir 项目根目录，用于保存 qr.png
     * @param shareRoot 初始共享目录
     * @param port 监听端口，0 表示由系统分配
     * @param host 监听地址，0.0.0.0 表示所有网卡
     * @param limitKbps 限速，单位 KB/s，0 表示不限速
     * @param noResetAdmin true 表示不重置 admin 密码
     * @param qrEnabled 是否启用扫码登录
     * @throws IOException 端口被占用、权限不足等导致 HTTP 服务无法启动
     */
    public ConsoleFrame(Path projectDir, Path shareRoot, int port, String host,
                        int limitKbps, boolean noResetAdmin, boolean qrEnabled)
            throws IOException {
        // 调用父类 JFrame 的构造器设置窗口标题；这条语句必须是构造器
        // 的第一条语句。Config.VERSION 让标题自动跟随版本号。
        super("局域网文件共享 | 管理控制台 V" + Config.VERSION);
        // 保存构造参数。final 字段必须在构造器中赋值，之后不能再改。
        this.projectDir = projectDir;
        this.shareRoot = shareRoot;
        this.port = port;
        this.host = host;
        this.limitKbps = limitKbps;
        this.noResetAdmin = noResetAdmin;
        this.qrEnabled = qrEnabled;

        // 第一步：设置 Look and Feel、全局颜色/字体，并计算窗口大小。
        applyTheme();
        // 第二步：创建并组装所有 Swing 组件；此时窗口还没有显示。
        buildUi();
        // 第三步：创建 Config、Server、Monitor 并开始监听端口；
        // 若端口被占用会抛 IOException，由 Main 显示错误对话框。
        startServer();

        // Swing Timer：每 1000ms（1 秒）在 EDT 上调用一次 refreshAll。
        // 第二个参数是 ActionListener 函数式接口，lambda 的 e 是 ActionEvent，
        // 这里不需要使用它。Timer 的回调天然在 EDT 中，可安全改界面。
        refreshTimer = new Timer(1000, e -> refreshAll());
        // 启动定时器。start() 只是登记周期任务，不会阻塞当前线程。
        refreshTimer.start();
        // 立即刷新一次，避免窗口刚出现时指标区域空白一秒。
        refreshAll();

        // 点击右上角关闭按钮时先不退出：交给下面的 windowClosing 做确认，
        // 否则用户可能误关窗口而导致服务突然中断。
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        // 注册窗口监听器。WindowAdapter 是适配器类，这里用匿名内部类
        // 只重写 windowClosing；new WindowAdapter() { ... } 同时完成了
        // “定义子类”和“创建实例”两件事。
        addWindowListener(new WindowAdapter() {
            // 窗口关闭事件：交给 exitApp() 做确认、停服务和退出。
            @Override
            public void windowClosing(WindowEvent e) {
                // 用户确认关闭时执行退出流程：停 Timer、停服务、释放窗口。
                exitApp();
            }
        });
    }

    // ------------------------------------------------------------------
    // 主题与基础组件
    // ------------------------------------------------------------------

    /**
     * 应用深色主题：切换系统外观、覆盖 UIManager 的默认颜色/字体，
     * 并根据屏幕大小设置窗口初始尺寸。
     *
     * <p>副作用：UIManager 的 put 是全局设置，会影响之后创建的所有
     * Swing 组件，因此必须在 buildUi() 之前调用。本方法只能在 EDT 中
     * 执行，否则 Swing 的线程模型会被破坏。</p>
     */
    private void applyTheme() {
        try {
            // Look and Feel（LAF）决定控件的外观。这里取“当前操作系统的
            // 外观类名”，让按钮、滚动条等尽量贴近 Windows/macOS 原生风格；
            // setLookAndFeel 可能抛受检异常，下面统一捕获。
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // 若系统外观不可用（例如精简的 Linux 环境），忽略异常，
            // 继续使用 Java 默认的 Metal 外观。换肤失败不应导致程序无法启动。
            // 使用默认外观
        }
        // UIManager 是一张全局“键 → 值”表，键名由 LAF 约定。
        // 下面集中覆盖标签、面板、提示框、表格、按钮、输入框等默认样式，
        // 保证深色背景下不会出现黑字黑底或白底表头。
        // 注意：这些设置只影响之后新建的组件，所以要在 buildUi() 前执行。
        UIManager.put("Label.foreground", TEXT);
        UIManager.put("Label.font", UI_FONT);
        UIManager.put("Panel.background", PANEL);
        UIManager.put("ToolTip.background", CARD);
        UIManager.put("ToolTip.foreground", TEXT);
        UIManager.put("ToolTip.font", UI_FONT);
        UIManager.put("Table.selectionBackground", new Color(51, 65, 85));
        UIManager.put("Table.selectionForeground", TEXT);
        UIManager.put("Table.gridColor", BORDER);
        UIManager.put("TableHeader.background", PANEL);
        UIManager.put("TableHeader.foreground", DIM);
        UIManager.put("ScrollPane.background", BG);
        UIManager.put("Viewport.background", BG);
        UIManager.put("OptionPane.background", PANEL);
        UIManager.put("OptionPane.messageForeground", TEXT);
        UIManager.put("Button.font", UI_FONT);
        UIManager.put("Button.foreground", Color.BLACK);
        UIManager.put("TextField.font", UI_FONT);
        UIManager.put("TextArea.font", UI_FONT);
        UIManager.put("ComboBox.font", UI_FONT);
        UIManager.put("CheckBox.font", UI_FONT);
        UIManager.put("RadioButton.font", UI_FONT);
        UIManager.put("Table.font", UI_FONT);
        UIManager.put("List.font", UI_FONT);
        UIManager.put("MenuItem.font", UI_FONT);
        UIManager.put("Menu.font", UI_FONT);
        UIManager.put("OptionPane.messageFont", UI_FONT);
        UIManager.put("OptionPane.buttonFont", UI_FONT);
        // 分隔条也设成边框色；后面还会用自定义 UI 精确绘制 2 像素细线。
        UIManager.put("SplitPaneDivider.bgColor", BORDER);
        // JFrame 自身的背景色：当内容面板没有完全覆盖时，露出的部分也是深色。
        setBackground(BG);

        // 根据屏幕大小自适应：1366x768 这类小屏笔记本也能完整显示，
        // 各区域之后还可以用分隔条自由拖动调整。
        // Toolkit.getDefaultToolkit() 取得 AWT 工具包，getScreenSize() 返回
        // 主屏幕分辨率（像素）。下面用 Math.max/min 把窗口限制在合理范围：
        // 先给屏幕宽高各减去任务栏/标题栏的余量，再限制最小 900×600、
        // 最大 1280×860，避免窗口超出屏幕或小得看不清。
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        // 内层 Math.max 保证不小于 900，外层 Math.min 保证不超过 1280。
        int width = Math.min(1280, Math.max(900, screen.width - 80));
        int height = Math.min(860, Math.max(600, screen.height - 110));
        // 用户手动缩放时不能小于这个尺寸，否则表格和日志会挤在一起。
        setMinimumSize(new Dimension(860, 560));
        // 应用上面算出的初始宽高。
        setSize(width, height);
        // 参数为 null 表示相对整个屏幕居中；若传 this 则是相对父窗口。
        setLocationRelativeTo(null);
    }

    /**
     * 搭建窗口骨架：根面板使用 BorderLayout，北边是头部，中间是
     * 左右分栏（资源区 / 设备区），底部是可拖动的日志区。
     *
     * <p>只在构造器中调用一次。方法内部只创建组件和布局，不读取业务数据；
     * 数据由随后的 refreshAll() 填入。必须在 EDT 中调用。</p>
     */
    private void buildUi() {
        // BorderLayout 把容器分成 NORTH/SOUTH/WEST/EAST/CENTER 五块，
        // CENTER 会自动占据剩余空间，窗口缩放时只有 CENTER 跟着变大。
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(BG);
        // 替换 JFrame 默认的 contentPane；之后所有组件都加到 root 上。
        setContentPane(root);

        // 头部固定高度，放在 NORTH；窗口变高时它不会被拉伸。
        root.add(buildHeader(), BorderLayout.NORTH);

        // 左侧资源区包含 4 张指标卡和运行状态文本。
        JPanel leftPanel = buildLeftPanel();
        // 用 JScrollPane 包住左栏：窗口太矮时出现垂直滚动条；
        // 水平方向永不滚动（HORIZONTAL_SCROLLBAR_NEVER），避免卡片被截断。
        // JScrollPane 的内部结构是“视口（viewport）+ 滚动条 + 边角”。
        JScrollPane leftScroll = new JScrollPane(leftPanel,
                JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        // 去掉滚动面板默认的凹槽边框，让它融入深色背景。
        leftScroll.setBorder(null);
        // viewport 是真正显示 leftPanel 的区域，单独设置背景色。
        leftScroll.getViewport().setBackground(BG);
        // 鼠标滚轮每滚一格移动 18 像素；默认值通常太小，滚动体验差。
        leftScroll.getVerticalScrollBar().setUnitIncrement(18);
        // 点击滚动条空白处（翻页）时移动 120 像素。
        leftScroll.getVerticalScrollBar().setBlockIncrement(120);
        // 左栏最小宽 300，高度 0 表示高度由布局管理器决定。
        leftScroll.setMinimumSize(new Dimension(300, 0));
        // 初始宽度 470 像素；这个值与下面分隔条的初始位置保持一致。
        leftScroll.setPreferredSize(new Dimension(470, 0));

        // 设为透明，让父容器的深色背景透出来，避免出现一块块色差。
        // 右栏：二维码/密码区在上（NORTH），设备表格在中（CENTER）；
        // 构造参数 (0, 10) 表示“水平间距 0、垂直间距 10”。
        JPanel right = new JPanel(new BorderLayout(0, 10));
        right.setOpaque(false);
        // 快捷面板固定高度，保证一打开窗口就能看到二维码和 admin 密码。
        right.add(buildQuickPanel(), BorderLayout.NORTH);
        // 设备面板占满剩余空间；表格会随窗口一起缩放。
        right.add(buildDevicePanel(), BorderLayout.CENTER);

        // 左右两栏可拖动分隔条自由调整宽度（资源监控 / 设备与二维码）
        // JSplitPane 把两个组件放在一起，中间有可拖动的分隔条。
        // HORIZONTAL_SPLIT 表示左右排列（分隔条是竖线），
        // 第二个参数在左，第三个参数在右。
        JSplitPane horizontal = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, leftScroll, right);
        // 拖动分隔条时实时重新布局（true），而不是等松手后才刷新。
        // resizeWeight 决定“窗口变大时新增空间怎么分”：0.34 表示
        // 约 34% 给左栏、66% 给右栏；0 表示全给右边，1 表示全给左边。
        horizontal.setResizeWeight(0.34);
        horizontal.setContinuousLayout(true);
        // 用自定义 UI 把分隔条画成深色 2 像素细线。
        styleSplitPane(horizontal);
        // 保存引用，窗口显示后 applyInitialLayout() 用它设置精确位置。
        horizontalSplit = horizontal;

        // 再包一层 center 面板，用来给左右分栏留出左右各 10 像素的外边距。
        JPanel center = new JPanel(new BorderLayout());
        center.setBackground(BG);
        // EmptyBorder(上, 左, 下, 右)：只占空间、不画线，用作留白。
        center.setBorder(new EmptyBorder(0, 10, 6, 10));
        // 左右分栏占满 center。
        center.add(horizontal, BorderLayout.CENTER);

        // 主区域与日志区域也可拖动上下调整高度
        // 日志面板高度固定，放在下面的垂直分栏中。
        logPanel = buildLogPanel();
        // 垂直分栏：上面是主区域 center，下面是日志 logPanel；
        // VERTICAL_SPLIT 的分隔条是横线，可上下拖动。
        JSplitPane vertical = new JSplitPane(JSplitPane.VERTICAL_SPLIT, center, logPanel);
        // 窗口变高时约 82% 的新空间给主区域，其余给日志区。
        vertical.setResizeWeight(0.82);
        vertical.setContinuousLayout(true);
        // 同样换成深色自定义分隔条。
        styleSplitPane(vertical);
        // 保存引用，供 applyInitialLayout() 计算日志区高度。
        verticalSplit = vertical;

        // 垂直分栏占据根面板中央的全部剩余空间。
        root.add(vertical, BorderLayout.CENTER);
    }

    /**
     * 统一分隔条外观：深色细条，避免 Windows 外观默认的亮色分割线。
     *
     * <p>通过替换 JSplitPane 的 UI 委托并重写分隔条的 paint 方法，
     * 完全接管 10 像素分隔条区域的绘制。</p>
     *
     * @param split 要设置样式的分隔面板；调用方保证非 null
     */
    private static void styleSplitPane(JSplitPane split) {
        // 下面用匿名内部类替换分隔条 UI：BasicSplitPaneUI 是 Swing 的基础
        // 实现，createDefaultDivider() 负责创建“分隔条”组件；重写它就能
        // 换成一个会画深色细线的子类。
        // setUI(...) 是 Swing 的“可插拔外观”机制：组件把绘制委托给 UI 对象。
        // new BasicSplitPaneUI() { ... } 既是子类定义，也是实例创建。
        split.setUI(new javax.swing.plaf.basic.BasicSplitPaneUI() {
            // 重写工厂方法：返回自定义的分隔条，替换 BasicSplitPaneUI 默认实现。
            @Override
            public javax.swing.plaf.basic.BasicSplitPaneDivider createDefaultDivider() {
                // BasicSplitPaneDivider 是分隔条本身（一个容器）。构造参数 this
                // 指向上面的 BasicSplitPaneUI 实例，分隔条通过它取得方向等信息。
                // 这里再次用匿名子类重写 paint，完全接管绘制。
                return new javax.swing.plaf.basic.BasicSplitPaneDivider(this) {
                    // paint 在每次重绘时被调用。g 是画笔，坐标原点在组件左上角。
                    @Override
                    public void paint(java.awt.Graphics g) {
                        // 先用背景色填满整个分隔条区域，擦掉旧内容。
                        g.setColor(BG);
                        // fillRect(x, y, width, height)：填充一个矩形。
                        g.fillRect(0, 0, getWidth(), getHeight());
                        // 换成边框色，准备画中间那条细线。
                        g.setColor(BORDER);
                        // 判断分栏方向：HORIZONTAL_SPLIT 表示左右分栏，
                        // 分隔条是竖直的，因此画一条 2 像素宽的竖线；
                        // 否则是上下分栏，画一条 2 像素高的横线。
                        if (getBasicSplitPaneUI().getOrientation()
                                == JSplitPane.HORIZONTAL_SPLIT) {
                            // 竖线：x 取宽度中点再减 1，宽 2、高等于整个分隔条。
                            g.fillRect(getWidth() / 2 - 1, 0, 2, getHeight());
                        } else {
                            // 横线：y 取高度中点再减 1，宽等于整个分隔条、高 2。
                            g.fillRect(0, getHeight() / 2 - 1, getWidth(), 2);
                        }
                    }
                };
            }
        });
        split.setBorder(null);
        // 分隔条总宽度/高度为 10 像素，用户更容易用鼠标抓住；
        // 其中只有中间 2 像素是可见细线，其余是背景色。
        split.setDividerSize(10);
        split.setOpaque(false);
        split.setBackground(BG);
    }

    /**
     * 窗口显示后再设置分隔条位置，避免在尺寸为 0 时计算导致日志区被挤掉。
     *
     * <p>由 setVisible(true) 通过 invokeLater 调用，此时第一次布局已经完成，
     * getHeight() 才有真实值。方法只调整分隔条位置，不创建组件。</p>
     */
    private void applyInitialLayout() {
        // 防御性判断：理论上 buildUi() 已经赋值，但保证方法单独调用也不崩溃。
        if (horizontalSplit != null) {
            // 左栏初始宽度 470 像素，与 leftScroll 的 preferredSize 一致。
            horizontalSplit.setDividerLocation(470);
        }
        // 只有两个组件都存在时才计算上下分栏位置。
        if (verticalSplit != null && logPanel != null) {
            // total 是整个垂直分栏的当前高度（像素）。
            int total = verticalSplit.getHeight();
            // 高度为 0 说明窗口还没真正显示/布局，此时计算没有意义，
            // 直接跳过，等下一次布局完成后再设置。
            if (total > 0) {
                // 日志区至少保留 100 像素，避免太小看不见；
                // preferredSize 是 buildLogPanel() 里设置的 110 或 150。
                int logHeight = Math.max(100, logPanel.getPreferredSize().height);
                // 分隔条位置 = 总高度 - 日志高度 - 分隔条自身厚度。
                // 外层 Math.max(240, ...) 保证上方主区域至少 240 像素，
                // 防止窗口很矮时日志区把主区域挤没。
                verticalSplit.setDividerLocation(Math.max(240,
                        total - logHeight - verticalSplit.getDividerSize()));
            }
        }
    }

    /**
     * 重写 JFrame.setVisible：先让父类完成真正的显示，再在 EDT 队列末尾
     * 安排一次 applyInitialLayout()。
     *
     * <p>为什么不能直接调用？因为 setVisible 返回时组件可能还没完成布局，
     * 此时 getHeight() 为 0。invokeLater 把任务排到当前事件处理完之后，
     * 那时尺寸已经确定。参数 visible=false 时不需要调整布局。</p>
     *
     * @param visible true 显示窗口，false 隐藏窗口
     */
    @Override
    public void setVisible(boolean visible) {
        // 调用父类实现：真正创建/显示原生窗口，并触发第一次布局。
        super.setVisible(visible);
        // 只有显示窗口时才需要调整分隔条；隐藏窗口时尺寸没有意义。
        if (visible) {
            // invokeLater 把 Runnable 投递到 EDT 的事件队列尾部，当前方法
            // 返回后才执行。this::applyInitialLayout 是方法引用，等价于
            // () -> applyInitialLayout()，这里作为 Runnable 使用。
            SwingUtilities.invokeLater(this::applyInitialLayout);
        }
    }

    /**
     * 根据屏幕高度选择日志区初始高度。
     *
     * @return 小屏（高度不超过 800 像素）返回 110，否则返回 150
     */
    private static int buildLogPanelHeight() {
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        // 三元运算符：条件 ? 真值 : 假值。小屏笔记本留给主区域更多空间，
        // 大屏则多显示几行日志。
        return screen.height <= 800 ? 110 : 150;
    }

    /**
     * 构建顶部头部区域：两行标题、一排操作按钮，以及 2×2 的信息栏。
     *
     * <p>结构：outer 使用 BorderLayout，NORTH 放 top，SOUTH 放 info；
     * top 内部再分 NORTH（标题组）和 SOUTH（按钮组）。按钮通过 lambda
     * 注册 ActionListener，点击后由 EDT 调用对应方法。</p>
     *
     * @return 组装好的头部面板，由 buildUi() 放到根面板的 NORTH
     */
    private JPanel buildHeader() {
        // 最外层容器：上下两块（标题/按钮 + 信息栏）。
        JPanel outer = new JPanel(new BorderLayout());
        // 头部整体使用 PANEL 色，与左侧背景形成轻微层次。
        outer.setBackground(PANEL);
        // MatteBorder(上, 左, 下, 右, 颜色)：只在底部画 1 像素线，
        // 作为头部与下方内容的分隔。
        outer.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, BORDER));

        // 上半部分：标题在 NORTH，按钮在 SOUTH；
        // (12, 6) 是组件之间的水平/垂直间距。
        JPanel top = new JPanel(new BorderLayout(12, 6));
        // 透明：让 outer 的 PANEL 背景透出来。Swing 的 JPanel 默认不透明。
        top.setOpaque(false);
        // 内边距：上 12、左 18、下 6、右 18，避免文字贴边。
        top.setBorder(new EmptyBorder(12, 18, 6, 18));

        // 标题组：用 BoxLayout(Y_AXIS) 把主标题和副标题纵向排列。
        JPanel titles = new JPanel();
        titles.setOpaque(false);
        // BoxLayout 按组件的 preferredSize 依次排列；Y_AXIS 表示从上到下。
        // 与 GridLayout 不同，它不会把组件强行拉成同样大小。
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        // JLabel 是“只能显示、不能编辑”的文字标签。
        JLabel title = new JLabel("局域网文件共享 | 管理控制台");
        // deriveFont(样式, 字号) 基于 UI_FONT 派生一个新字体：
        // 不改变原字体对象，只返回加粗、20 像素的新 Font。
        title.setFont(UI_FONT.deriveFont(Font.BOLD, 20f));
        title.setForeground(TEXT);
        // 副标题用 + 拼接字符串；Config.VERSION 是编译期常量，
        // 因此版本号变化时这里会自动跟着变。
        JLabel subtitle = new JLabel("Java 版 V" + Config.VERSION
                + "  |  实时资源监控  |  设备连接管理  |  扫码免密登录");
        subtitle.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
        subtitle.setForeground(DIM);
        titles.add(title);
        // Box.createVerticalStrut(3) 创建一个固定 3 像素高的“弹簧”，
        // 用来在标题和副标题之间留出精确间距。
        titles.add(Box.createVerticalStrut(3));
        titles.add(subtitle);

        // FlowLayout 像“文字排版”一样从左到右排列组件，放不下就换行；
        // LEFT 表示整体靠左，8 是水平间距，2 是垂直间距。
        // 这里放状态文字和四个操作按钮。
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        actions.setOpaque(false);
        // 状态标签先显示“启动中...”，随后 refreshAll() 会改成“运行中”。
        statusLabel = new JLabel("启动中...");
        // 使用预先派生的加粗字体，避免每次刷新都新建 Font 对象。
        statusLabel.setFont(UI_FONT_BOLD);
        // 启动中用黄色表示“尚未就绪”。
        statusLabel.setForeground(YELLOW);
        // 把状态标签加入按钮行。
        actions.add(statusLabel);
        // 状态文字和第一个按钮之间留 10 像素固定间距。
        actions.add(Box.createHorizontalStrut(10));

        // makeButton 统一设置字体、颜色、边框和手型光标；
        // 第二个参数只用于边框颜色。
        JButton openBtn = makeButton("打开网页", ACCENT);
        // ActionListener 是函数式接口（只有一个 actionPerformed 方法），
        // 因此可以用 lambda。e 是 ActionEvent（这里不需要用）；
        // 用户点击后，Swing 会在 EDT 中调用 openWeb()。
        openBtn.addActionListener(e -> openWeb());
        actions.add(openBtn);

        // 深绿色边框按钮：更换共享目录。
        JButton rootBtn = makeButton("选择共享目录", new Color(20, 83, 45));
        // 点击后打开“选择共享目录”对话框。
        rootBtn.addActionListener(e -> chooseShareRoot());
        actions.add(rootBtn);

        // 灰蓝色边框按钮：修改共享目录、端口和限速。
        JButton settingsBtn = makeButton("服务设置", new Color(51, 65, 85));
        // 点击后打开服务设置对话框；确认修改会重启服务。
        settingsBtn.addActionListener(e -> showSettings());
        actions.add(settingsBtn);

        // 启动/停止切换按钮。初始状态是“停止服务”，因为构造器已启动服务；
        // refreshAll() 和 stopServer() 会根据实际状态改写文字。
        startStopBtn = makeButton("停止服务", new Color(71, 85, 105));
        // 点击后由 toggleServer() 判断当前是启动还是停止，并做二次确认。
        startStopBtn.addActionListener(e -> toggleServer());
        actions.add(startStopBtn);

        // 标题组放在 top 的上方。
        top.add(titles, BorderLayout.NORTH);
        // 按钮行放在 top 的下方，因此标题和按钮会上下排列。
        top.add(actions, BorderLayout.SOUTH);
        // 整个上半部分放在头部外层的上方。
        outer.add(top, BorderLayout.NORTH);

        // GridLayout(行, 列, 水平间距, 垂直间距)：把信息栏分成 2×2 网格，
        // 每个格子大小相同，组件会自动填满格子。
        JPanel info = new JPanel(new GridLayout(2, 2, 18, 4));
        // 透明，露出头部的 PANEL 背景。
        info.setOpaque(false);
        // 信息栏的左右留白与上方标题对齐，底部留 12 像素。
        info.setBorder(new EmptyBorder(0, 18, 12, 18));
        // infoValue(...) 创建一个统一风格的只读文本标签；
        // 这里先放占位符“-”，服务启动后 refreshAll() 会写入真实地址。
        urlLabel = infoValue("-");
        rootLabel = infoValue("-");
        ipLabel = infoValue("-");
        usageLabel = infoValue("-");
        // 把鼠标指针改成“手型”，提示用户这个标签可以点击。
        // Cursor.getPredefinedCursor(...) 取得系统预定义光标。
        urlLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        // 鼠标悬停时显示提示文字。
        urlLabel.setToolTipText("点击打开网页");
        // MouseListener 是接口，MouseAdapter 已用空方法实现了它的 5 个方法。
        // 这里创建匿名子类，只重写 mouseClicked；new MouseAdapter() { ... }
        // 同时完成“定义子类”和“创建对象”。
        urlLabel.addMouseListener(new MouseAdapter() {
            // 点击“访问地址”标签：用系统浏览器打开网页。
            @Override
            public void mouseClicked(MouseEvent e) {
                openWeb();
            }
        });
        // 共享目录标签同样改成手型光标。
        rootLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        // 悬停提示：说明点击后可以更换目录。
        rootLabel.setToolTipText("点击更换要共享的磁盘或文件夹");
        // 再创建一个匿名的 MouseAdapter，只处理“点击共享目录标签”。
        rootLabel.addMouseListener(new MouseAdapter() {
            // 点击“共享目录”标签：打开目录选择对话框。
            @Override
            public void mouseClicked(MouseEvent e) {
                chooseShareRoot();
            }
        });
        // infoBlock(标题, 值标签) 把“小标题 + 值”组合成一个纵向块；
        // 四个块依次放进 2×2 网格。
        info.add(infoBlock("访问地址", urlLabel));
        info.add(infoBlock("共享目录（点击可更换）", rootLabel));
        info.add(infoBlock("局域网 / 监听", ipLabel));
        info.add(infoBlock("服务时长", usageLabel));
        // 信息栏放在头部外层下方。
        outer.add(info, BorderLayout.SOUTH);
        return outer;
    }

    /**
     * 构建左侧资源区：4 张实时指标卡片（2×2）和“运行状态”文本。
     *
     * <p>使用 BoxLayout(Y_AXIS) 纵向排列，并给卡片设置固定高度和
     * maximumSize，防止窗口变高时曲线被拉长；空间不足时由外层
     * JScrollPane 提供滚动。所有指标由 refreshAll() 每秒更新。</p>
     *
     * @return 左栏面板，由 buildUi() 包进 JScrollPane
     */
    private JPanel buildLeftPanel() {
        // 用 BoxLayout + 固定高度，保证每张卡片（含实时曲线）在任何窗口尺寸下
        // 都保持完整大小；空间不足时由外层滚动条负责，而不是把曲线压扁。
        // 左栏根面板：稍后设置 BoxLayout 和背景色。
        JPanel left = new JPanel();
        left.setBackground(BG);
        // 纵向盒子布局：标题、指标网格、状态卡片从上到下排列。
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.setBorder(new EmptyBorder(12, 10, 8, 6));

        // MetricCard 是本文件末尾定义的内部类，负责“标题 + 数值 + 曲线”。
        // 第二个参数是曲线颜色：CPU 用青色。
        cpuCard = new MetricCard("CPU 占用", CYAN);
        memCard = new MetricCard("内存", GREEN);
        netCard = new MetricCard("网络吞吐", ACCENT);
        diskCard = new MetricCard("共享盘", YELLOW);
        // 2×2 网格，四张卡片各占一格，卡片之间横竖各留 10 像素。
        JPanel metrics = new JPanel(new GridLayout(2, 2, 10, 10));
        metrics.setOpaque(false);
        // BoxLayout 用 alignmentX 决定组件在“垂直于排列方向”上的对齐；
        // LEFT_ALIGNMENT 表示左对齐，避免网格居中留下不对称空白。
        metrics.setAlignmentX(Component.LEFT_ALIGNMENT);
        metrics.add(cpuCard);
        metrics.add(memCard);
        metrics.add(netCard);
        metrics.add(diskCard);
        // 首选尺寸：宽 440、高 330，作为布局计算和初始显示的参考值。
        metrics.setPreferredSize(new Dimension(440, 330));
        // 最小宽度 280：窗口变窄时卡片仍能显示数值；高度保持 330。
        metrics.setMinimumSize(new Dimension(280, 330));
        // 最大宽度设为 Integer.MAX_VALUE，允许横向铺满左栏；
        // 最大高度固定 330，防止 BoxLayout 把卡片纵向拉长。
        metrics.setMaximumSize(new Dimension(Integer.MAX_VALUE, 330));

        // 小节标题：资源占用。sectionTitle 统一字体和下方间距。
        left.add(sectionTitle("资源占用（实时曲线）"));
        // 把四张指标卡放进左栏。
        left.add(metrics);

        // 指标区与运行状态区之间留 10 像素。
        left.add(Box.createVerticalStrut(10));
        // 第二个小节标题。
        left.add(sectionTitle("运行状态"));
        // cardPanel() 返回一个带圆角线框和内边距的卡片容器。
        JPanel infoCard = cardPanel();
        // 卡片内部用 BorderLayout，文本区域占满 CENTER。
        infoCard.setLayout(new BorderLayout());
        // JTextArea(行数, 列数)：4 行、约 20 列的初始大小；
        // 这两个数字只是首选尺寸提示，实际大小由布局管理器决定。
        infoArea = new JTextArea(4, 20);
        // 只读：用户不能修改运行状态文本。
        infoArea.setEditable(false);
        // 透明背景，让下方卡片的 CARD 色透出来。
        infoArea.setOpaque(false);
        infoArea.setForeground(DIM);
        infoArea.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
        // 自动换行：一行太长时折到下一行，避免出现横向滚动条。
        infoArea.setLineWrap(true);
        // false 表示按“字符”换行，而不是按英文单词换行；
        // 对中文来说必须这样，否则一长串中文会被当成一个单词而不换行。
        infoArea.setWrapStyleWord(false);
        // 文本区域填满卡片中央。
        infoCard.add(infoArea, BorderLayout.CENTER);
        // 状态卡片首选宽 440、高 128，足够显示 4 行状态信息。
        infoCard.setPreferredSize(new Dimension(440, 128));
        infoCard.setMinimumSize(new Dimension(280, 128));
        // 宽度可随左栏拉伸，高度固定 128，避免被 BoxLayout 拉高。
        infoCard.setMaximumSize(new Dimension(Integer.MAX_VALUE, 128));
        // 把状态卡片放到左栏。
        left.add(infoCard);

        // 面板比可视区域高时，底部留白由滚动条代替，保证内容不被压缩
        // 垂直“胶水”：吸收剩余空间，把上面的内容顶到顶部；
        // 如果面板比视口矮，空白出现在底部而不是把卡片拉开。
        left.add(Box.createVerticalGlue());
        return left;
    }

    /**
     * 顶部快捷面板：左侧二维码，右侧扫码地址 + 管理员初始密码。
     * 放在设备表格上方，保证一打开窗口就能看到（不需要滚动）。
     *
     * <p>本方法只创建控件和绑定按钮回调；二维码图片和密码文字由
     * refreshQr(...) / updateAdminField() 在服务启动后填入。</p>
     *
     * @return 组装好的快捷面板，由 buildUi() 放到右栏 NORTH
     */
    private JPanel buildQuickPanel() {
        // 快捷面板：左边二维码，右边文字与按钮；水平间距 14 像素。
        JPanel card = new JPanel(new BorderLayout(14, 0));
        // 卡片背景色，比窗口背景亮一档。
        card.setBackground(CARD);
        // CompoundBorder 把两层边框组合起来：外层 1 像素线框，
        // 内层 EmptyBorder 提供 10/12 像素的内边距。
        card.setBorder(new CompoundBorder(new LineBorder(BORDER),
                new EmptyBorder(10, 12, 10, 12)));

        // 二维码图片标签；SwingConstants.CENTER 让文字/图标水平居中。
        qrImageLabel = new JLabel("正在生成...", SwingConstants.CENTER);
        // 二维码需要白色背景和四周留白（quiet zone），否则扫码识别率会下降。
        qrImageLabel.setOpaque(true);
        qrImageLabel.setBackground(Color.WHITE);
        qrImageLabel.setForeground(new Color(71, 85, 105));
        qrImageLabel.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
        // 缩略图显示区域 156×156 像素。
        qrImageLabel.setPreferredSize(new Dimension(156, 156));
        qrImageLabel.setBorder(new LineBorder(BORDER));
        // 二维码固定放在卡片左侧。
        card.add(qrImageLabel, BorderLayout.WEST);

        // 右半部分：标题、提示、URL、按钮、admin 密码行，纵向排列。
        JPanel right = new JPanel();
        right.setOpaque(false);
        // Y_AXIS：从上到下依次排列，间隔由 Box.createVerticalStrut 控制。
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));

        // 右半部分的小标题。
        JLabel title = new JLabel("手机扫码免密登录");
        title.setFont(UI_FONT.deriveFont(Font.BOLD, 14f));
        title.setForeground(TEXT);
        // BoxLayout 的横向对齐：左对齐，与下面的 URL 和按钮对齐。
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        // 一行操作提示，解释“刷新二维码”会作废旧码。
        JLabel hint = new JLabel("扫码后直接进入文件页面；刷新二维码会让旧码立即失效");
        hint.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
        hint.setForeground(DIM);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(title);
        right.add(Box.createVerticalStrut(3));
        right.add(hint);
        right.add(Box.createVerticalStrut(6));

        // 用只读的 JTextField 而不是 JLabel，是为了让用户能选中并复制 URL。
        qrUrlLabel = new JTextField("-");
        // 禁止编辑，但保留文本选择能力。
        qrUrlLabel.setEditable(false);
        // 透明背景，融入卡片。
        qrUrlLabel.setOpaque(false);
        // 去掉输入框默认的凹槽边框，看起来像普通文字。
        qrUrlLabel.setBorder(null);
        qrUrlLabel.setForeground(CYAN);
        qrUrlLabel.setFont(MONO.deriveFont(Font.PLAIN, 12f));
        qrUrlLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        // BoxLayout 会参考最大高度；限制为 22 像素，防止输入框被纵向拉高。
        qrUrlLabel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        qrUrlLabel.setToolTipText("扫描二维码即可免密进入文件页面");
        right.add(qrUrlLabel);
        right.add(Box.createVerticalStrut(6));

        // 三个二维码按钮：刷新、复制链接、放大；从左到右排列，间距 6。
        JPanel qrButtons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        qrButtons.setOpaque(false);
        qrButtons.setAlignmentX(Component.LEFT_ALIGNMENT);
        JButton refresh = makeButton("刷新二维码", ACCENT);
        // true 表示“重新生成二维码”：旧码立即失效，并保存新的 qr.png。
        refresh.addActionListener(e -> refreshQr(true));
        JButton copy = makeButton("复制链接", new Color(51, 65, 85));
        // 点击“复制链接”：读取文本框当前内容，写入系统剪贴板。
        // 第二个参数只用于日志里的说明文字。
        copy.addActionListener(e -> copyToClipboard(qrUrlLabel.getText(), "扫码链接"));
        JButton zoom = makeButton("放大", new Color(51, 65, 85));
        // 点击“放大”：弹出一个非模态对话框，显示 420×420 的大图。
        zoom.addActionListener(e -> showQrDialog());
        qrButtons.add(refresh);
        qrButtons.add(copy);
        qrButtons.add(zoom);
        right.add(qrButtons);
        right.add(Box.createVerticalStrut(8));

        // admin 密码行：左边标签、中间密码框、右边复制/重置按钮。
        JPanel adminRow = new JPanel(new BorderLayout(8, 0));
        adminRow.setOpaque(false);
        adminRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel adminLabel = new JLabel("admin 初始密码");
        adminLabel.setForeground(DIM);
        adminLabel.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
        // 密码框同样做成只读，防止误改；密码由服务端生成。
        adminPwdField = new JTextField("-");
        adminPwdField.setEditable(false);
        // 比卡片更深的背景，突出黄色密码文字。
        adminPwdField.setBackground(new Color(15, 23, 42));
        adminPwdField.setForeground(YELLOW);
        adminPwdField.setFont(MONO.deriveFont(Font.BOLD, 14f));
        // 外层细线框 + 内层 5/8 像素留白，让密码看起来像一个输入框。
        adminPwdField.setBorder(new CompoundBorder(new LineBorder(BORDER),
                new EmptyBorder(5, 8, 5, 8)));
        // 安全提示：密码只在本机界面显示，提醒用户不要截图分享。
        adminPwdField.setToolTipText("仅显示在管理控制台，请勿截图外传");
        adminRow.add(adminLabel, BorderLayout.WEST);
        adminRow.add(adminPwdField, BorderLayout.CENTER);

        JPanel adminButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        adminButtons.setOpaque(false);
        // “复制”按钮：把密码写入剪贴板；没有新密码时会被禁用。
        copyAdminBtn = makeButton("复制", new Color(51, 65, 85));
        // 点击后复制密码框内容；日志中只写“已复制管理员密码”，不打印密码本身。
        copyAdminBtn.addActionListener(e -> copyToClipboard(adminPwdField.getText(), "管理员密码"));
        // “重置”按钮：生成新的 admin 初始密码，并要求登录后强制修改。
        resetAdminBtn = makeButton("重置", new Color(120, 53, 15));
        // 点击后先弹确认框，确认后才调用服务端的重置方法。
        resetAdminBtn.addActionListener(e -> resetAdminPassword());
        adminButtons.add(copyAdminBtn);
        adminButtons.add(resetAdminBtn);
        adminRow.add(adminButtons, BorderLayout.EAST);
        // 把密码行加入右半部分。
        right.add(adminRow);
        // 底部胶水：吸收剩余高度，让上面的内容保持紧凑。
        right.add(Box.createVerticalGlue());

        // 右半部分占满卡片中央（二维码之外的区域）。
        card.add(right, BorderLayout.CENTER);
        return card;
    }

    /**
     * 构建设备表格区域：小标题、操作按钮、JTable 和底部提示。
     *
     * <p>表格采用“模型 + 视图”分离：DeviceTableModel 只负责提供
     * 行列数据和单元格值，JTable 负责显示，DeviceCellRenderer 负责
     * 每个单元格的颜色/字体。按钮的状态由 updateActionButtons()
     * 根据当前选中行统一维护。</p>
     *
     * @return 设备面板，由 buildUi() 放到右栏的 CENTER
     */
    private JComponent buildDevicePanel() {
        // 设备区外层：上中下三块，组件之间垂直间距 8 像素。
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        panel.setOpaque(false);
        // 顶部留 12、底部留 10，左右不留（由外层分栏负责）。
        panel.setBorder(new EmptyBorder(12, 0, 10, 0));

        // 表格上方：左边标题，下面一排操作按钮。
        JPanel top = new JPanel(new BorderLayout(0, 6));
        // 透明，让右栏背景透出来。
        top.setOpaque(false);
        // 复用 sectionTitle 的统一样式（14 像素加粗 + 下方间距）。
        JLabel title = sectionTitle("连接设备（实时）");
        // 标题放在左上角。
        top.add(title, BorderLayout.WEST);

        // 操作按钮行：暂停、禁用、断开、清理离线、刷新。
        // FlowLayout 从左到右排列，间距 6 像素。
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        actions.setOpaque(false);
        // 暂停按钮：临时阻断该设备的请求，但不注销会话。
        pauseBtn = makeButton("暂停", new Color(120, 53, 15));
        // 点击后调用 togglePause()，根据当前状态在“暂停/恢复”之间切换。
        pauseBtn.addActionListener(e -> togglePause());
        // 禁用按钮：阻断请求并注销该 IP 的所有会话，需要二次确认。
        disableBtn = makeButton("禁用", new Color(127, 29, 29));
        // 点击后调用 toggleDisable()；禁用/启用共用这一个按钮。
        disableBtn.addActionListener(e -> toggleDisable());
        // 断开按钮：只注销该设备的登录会话，不改变设备状态。
        disconnectBtn = makeButton("断开", new Color(51, 65, 85));
        // 点击后注销选中设备的会话，设备需要重新登录或扫码。
        disconnectBtn.addActionListener(e -> disconnectSelected());
        // 清理离线按钮：从设备列表中删除长时间不在线的记录。
        removeOfflineBtn = makeButton("清理离线", new Color(51, 65, 85));
        // 点击后调用 Devices.removeOffline()，返回删除的记录数。
        removeOfflineBtn.addActionListener(e -> removeOffline());
        JButton refresh = makeButton("刷新", new Color(51, 65, 85));
        // 手动刷新按钮：立即从 server.devices 取一次快照，不等 1 秒定时器。
        refresh.addActionListener(e -> refreshDeviceTable());
        // 按界面上的顺序依次加入按钮。
        actions.add(pauseBtn);
        actions.add(disableBtn);
        actions.add(disconnectBtn);
        actions.add(removeOfflineBtn);
        actions.add(refresh);
        // 按钮行放在标题下方。
        top.add(actions, BorderLayout.SOUTH);

        // 创建数据模型。此时 rows 为空，随后 refreshDeviceTable() 会填充。
        tableModel = new DeviceTableModel();
        // JTable 是“视图”，构造时绑定数据模型；模型变化会通知表格重绘。
        deviceTable = new JTable(tableModel);
        // 统一设置行高、颜色、列宽、选择监听和右键菜单。
        styleTable(deviceTable);
        // 表格放进滚动面板：行数超过可视高度时自动出现垂直滚动条。
        JScrollPane scroll = new JScrollPane(deviceTable);
        // 给表格四周加 1 像素边框，与深色背景区分。
        scroll.setBorder(new LineBorder(BORDER));
        // 视口背景设为表格卡片色，空白区域不会露出默认白色。
        scroll.getViewport().setBackground(CARD);
        // 鼠标滚轮每格滚动 18 像素。
        scroll.getVerticalScrollBar().setUnitIncrement(18);

        // 底部提示：把两个容易混淆的操作（暂停 vs 禁用）解释清楚。
        JLabel hint = new JLabel("提示：双击查看设备详情；暂停只临时阻断请求，禁用会同时注销该 IP 的会话。");
        hint.setForeground(DIM);
        hint.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
        // 提示文字与表格之间留一点间距。
        hint.setBorder(new EmptyBorder(2, 2, 0, 0));

        // 标题和按钮在上。
        panel.add(top, BorderLayout.NORTH);
        // 表格占满中间剩余空间。
        panel.add(scroll, BorderLayout.CENTER);
        // 提示固定在最下方。
        panel.add(hint, BorderLayout.SOUTH);
        return panel;
    }

    /**
     * 构建底部日志面板：标题 + 只读 JTextArea + JScrollPane。
     *
     * <p>日志区高度由 buildLogPanelHeight() 根据屏幕大小决定；
     * 用户也可以拖动上方的分隔条调整。appendLog() 负责追加内容，
     * 并在超过 500 行时删除最旧的一行。</p>
     *
     * @return 日志面板，由 buildUi() 放进垂直分栏的下方
     */
    private JPanel buildLogPanel() {
        // 日志外层：标题在上，文本区在中间。
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        // 日志区背景比主内容更深一档，形成“控制台”的视觉分区。
        panel.setBackground(PANEL);
        // 只画顶部 1 像素线，作为主区域与日志区的分隔。
        panel.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, BORDER));
        // 首选高度由屏幕高度决定（小屏 110，大屏 150）。
        panel.setPreferredSize(new Dimension(0, buildLogPanelHeight()));
        // 最小高度 70，保证拖动分隔条时至少还能看到几行日志。
        panel.setMinimumSize(new Dimension(0, 70));

        // 标题同时告诉用户“这里可以拖动调整”。
        JLabel title = new JLabel("控制台日志（可拖动上方分隔条调整高度）");
        title.setFont(UI_FONT_BOLD);
        title.setForeground(DIM);
        // 标题左侧留 14 像素，与日志文字对齐。
        title.setBorder(new EmptyBorder(6, 14, 0, 0));
        panel.add(title, BorderLayout.NORTH);

        // JTextArea 支持多行文本和自动换行，适合显示日志。
        logArea = new JTextArea();
        // 只读：用户不能编辑日志。
        logArea.setEditable(false);
        // 比窗口背景更深的颜色，模拟终端。
        logArea.setBackground(new Color(8, 13, 25));
        // 浅灰色文字，在深色背景上对比度足够。
        logArea.setForeground(new Color(203, 213, 225));
        // 日志里有大量中文，不能用 Consolas 这类不含中文字形的字体，
        // 否则会显示成方框/问号。
        logArea.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
        // 文本区内部留白，避免文字贴着边框。
        logArea.setBorder(new EmptyBorder(6, 12, 6, 12));
        // 长日志自动换行，避免出现横向滚动条。
        logArea.setLineWrap(true);
        JScrollPane scroll = new JScrollPane(logArea);
        scroll.setBorder(null);
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    /**
     * 统一设置设备表格的外观和交互。
     *
     * <p>包括：行高、斑马纹/选中色、列宽、表头渲染器、选择监听、
     * 双击查看详情、右键弹出菜单。这里只配置“视图”，不修改数据。</p>
     *
     * @param table 要设置的 JTable，调用方保证非 null
     */
    private void styleTable(JTable table) {
        // 表格内容区背景色。
        table.setBackground(CARD);
        table.setForeground(TEXT);
        table.setFont(UI_FONT);
        // 每行 30 像素，触摸屏/鼠标都容易点中。
        table.setRowHeight(30);
        // 关闭单元格之间的网格线，改用斑马纹和行间距区分。
        table.setShowGrid(false);
        // 单元格间距：水平 0、垂直 1，形成一条细细的行分隔线。
        table.setIntercellSpacing(new Dimension(0, 1));
        // 一次只能选中一行；多选会让“对哪个设备操作”变得不明确。
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setSelectionBackground(new Color(51, 65, 85));
        table.setSelectionForeground(TEXT);
        // 行数不足时，表格背景仍铺满整个视口，不会露出下面的白色。
        table.setFillsViewportHeight(true);
        // 窗口变宽时，从第二列开始按比例分配新增宽度；第一列尽量保持。
        table.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
        // 所有 Object 类型单元格都交给自定义渲染器：它负责斑马纹、
        // 状态颜色、加粗设备名等。JTable 会复用同一个渲染器实例。
        table.setDefaultRenderer(Object.class, new DeviceCellRenderer());
        // 取得表头组件（显示列名的哪一行）。
        JTableHeader header = table.getTableHeader();
        header.setBackground(PANEL);
        header.setForeground(DIM);
        header.setFont(UI_FONT_BOLD.deriveFont(Font.PLAIN, 12f));
        // 禁止拖动列头改变列顺序，避免用户把界面弄乱。
        header.setReorderingAllowed(false);
        // 表头高度固定 32 像素。
        header.setPreferredSize(new Dimension(0, 32));
        // 系统外观（Windows LAF）默认把表头画成白色，这里显式接管绘制，
        // 保证深色主题下表头颜色与整体一致。
        // 用匿名内部类替换表头渲染器。DefaultTableCellRenderer 本身是
        // JLabel 的子类，super.getTableCellRendererComponent(...) 会返回
        // 配置好文字的这个 JLabel，我们只需改颜色和边框。
        header.setDefaultRenderer(new DefaultTableCellRenderer() {
            // 表头渲染：每次重绘都重新设置背景、字体、对齐和边框。
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value,
                                                           boolean selected, boolean focused,
                                                           int row, int column) {
                // 调用父类拿到“已经设置好文本”的组件，并向下转型为 JLabel。
                // 参数依次是：表格、单元格值、是否选中、是否有焦点、行、列。
                JLabel label = (JLabel) super.getTableCellRendererComponent(table, value,
                        selected, focused, row, column);
                // JLabel 默认透明；设为不透明后 setBackground 才会生效。
                label.setOpaque(true);
                label.setBackground(PANEL);
                label.setForeground(DIM);
                label.setFont(UI_FONT_BOLD.deriveFont(Font.PLAIN, 12f));
                // 列名左对齐，与单元格内容对齐。
                label.setHorizontalAlignment(SwingConstants.LEFT);
                // 左右各留 8 像素，列名不贴边。
                label.setBorder(new EmptyBorder(0, 8, 0, 8));
                return label;
            }
        });
        // 9 列的初始宽度（像素），顺序与 DeviceTableModel.COLUMNS 一致：
        // 设备名、IP、MAC、状态、用户、下载、上传、请求、最后活动。
        int[] widths = {170, 120, 135, 80, 110, 85, 85, 70, 90};
        // 遍历所有列，把 widths[i] 应用为第 i 列的首选宽度。
        // 循环有两个终止条件：i 不能超过宽度数组长度，也不能超过实际列数。
        // 这样即使以后模型增减列，这里也不会数组越界。
        for (int i = 0; i < widths.length && i < table.getColumnModel().getColumnCount(); i++) {
            // ColumnModel 管理列；getColumn(i) 取得第 i 列，设置首选宽度。
            table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }

        // 选中行变化时触发 ListSelectionEvent；lambda 忽略事件对象 e，
        // 直接根据当前选中设备刷新按钮的可用状态和文字。
        table.getSelectionModel().addListSelectionListener(e -> updateActionButtons());
        // 给表格添加鼠标监听：左键双击看详情，右键弹菜单。
        table.addMouseListener(new MouseAdapter() {
            // 鼠标点击：只有双击（或更多）才打开设备详情。
            @Override
            public void mouseClicked(MouseEvent e) {
                // getClickCount() 返回连续点击次数；>=2 表示双击或三击。
                // 满足时打开详情对话框；单击只选中行，不弹窗。
                if (e.getClickCount() >= 2) {
                    showDeviceDetails();
                }
            }

            // 鼠标按下：Windows 的右键菜单通常在这个事件触发。
            @Override
            public void mousePressed(MouseEvent e) {
                popupIfNeeded(e);
            }

            // 鼠标松开：macOS 的右键菜单通常在这个事件触发。
            @Override
            public void mouseReleased(MouseEvent e) {
                popupIfNeeded(e);
            }

            // 右键菜单的触发方式在不同平台不同：Windows 在 mousePressed，
            // macOS 常在 mouseReleased，所以两个事件都调用本方法。
            private void popupIfNeeded(MouseEvent e) {
                // isPopupTrigger() 判断当前鼠标事件是否是“弹出菜单”手势。
                // 不是（普通左键）就直接返回，避免每次点击都弹菜单。
                if (!e.isPopupTrigger()) {
                    return;
                }
                // 把鼠标坐标换算成行号；点在空白处会返回 -1。
                int row = deviceTable.rowAtPoint(e.getPoint());
                // 点在表格空白区域：不选中任何行，也不弹菜单。
                if (row < 0) {
                    return;
                }
                // 右键点在有效行上：先选中该行，菜单操作才有明确目标。
                deviceTable.setRowSelectionInterval(row, row);
                // JPopupMenu 是浮动菜单；JMenuItem 是其中的一项。
                JPopupMenu menu = new JPopupMenu();
                // 菜单项复用了工具栏的四个操作，逻辑完全一致。
                JMenuItem pause = new JMenuItem("暂停 / 恢复");
                pause.addActionListener(a -> togglePause());
                JMenuItem disable = new JMenuItem("禁用 / 启用");
                disable.addActionListener(a -> toggleDisable());
                JMenuItem disconnect = new JMenuItem("断开连接");
                disconnect.addActionListener(a -> disconnectSelected());
                JMenuItem detail = new JMenuItem("查看详情");
                detail.addActionListener(a -> showDeviceDetails());
                menu.add(pause);
                menu.add(disable);
                menu.add(disconnect);
                // 在“断开连接”和“查看详情”之间画一条分隔线。
                menu.addSeparator();
                menu.add(detail);
                // 以鼠标坐标为锚点显示菜单；坐标相对于 deviceTable。
                menu.show(deviceTable, e.getX(), e.getY());
            }
        });
    }

    /**
     * 创建统一风格的小节标题。
     *
     * @param text 标题文字
     * @return 14 像素加粗、主文字色、左对齐的 JLabel
     */
    private JLabel sectionTitle(String text) {
        JLabel label = new JLabel(text);
        label.setFont(UI_FONT.deriveFont(Font.BOLD, 14f));
        label.setForeground(TEXT);
        // 上 4、左 2、下 8：与下面的内容拉开一点距离。
        label.setBorder(new EmptyBorder(4, 2, 8, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    /**
     * 创建一个通用卡片容器：CARD 背景、1 像素边框、12 像素内边距。
     *
     * <p>返回的 JPanel 默认是 FlowLayout，调用方可以再 setLayout(...)
     * 换成 BorderLayout 等布局。</p>
     *
     * @return 空白卡片面板
     */
    private JPanel cardPanel() {
        // 默认使用 FlowLayout；buildLeftPanel() 会把它改成 BorderLayout。
        JPanel card = new JPanel();
        card.setBackground(CARD);
        card.setBorder(new CompoundBorder(new LineBorder(BORDER),
                new EmptyBorder(12, 12, 12, 12)));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        return card;
    }

    /**
     * 创建头部信息栏中的“值”标签。
     *
     * @param text 初始文字，通常先传 "-" 作为占位
     * @return 主文字色、12 像素的 JLabel
     */
    private JLabel infoValue(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(TEXT);
        label.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
        return label;
    }

    /**
     * 把“小标题 + 值”组合成一个纵向小块，用于头部 2×2 信息栏。
     *
     * @param title 小标题文字（例如“访问地址”）
     * @param value 显示值的标签，由 refreshAll() 更新
     * @return 透明、纵向排列的小面板
     */
    private JPanel infoBlock(String title, JLabel value) {
        JPanel panel = new JPanel();
        panel.setOpaque(false);
        // 小标题在上，值在下；BoxLayout 会保留各自的 preferredSize。
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        // 小标题用 DIM 灰色、11 像素，弱化视觉层级。
        JLabel t = new JLabel(title);
        t.setForeground(DIM);
        t.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
        panel.add(t);
        panel.add(value);
        return panel;
    }

    /**
     * 创建统一风格的按钮。
     *
     * <p>注意参数名 background 实际用作“边框颜色”，按钮填充色固定为
     * 浅色（241/245/249），文字为黑色。这样在不同深色底色上都能看清。</p>
     *
     * @param text 按钮文字
     * @param background 边框颜色
     * @return 配置好字体、光标、边框的 JButton
     */
    private JButton makeButton(String text, Color background) {
        // JButton 是带点击动画和键盘支持的标准按钮。
        JButton button = new JButton(text);
        button.setFont(UI_FONT.deriveFont(Font.BOLD, 12f));
        // 浅色填充配黑色文字，保证对比度。
        button.setForeground(Color.BLACK);
        // 近白色填充；在深色界面上像一块“亮色胶囊”。
        button.setBackground(new Color(241, 245, 249));
        // 只有不透明组件才会绘制背景色。
        button.setOpaque(true);
        // 让按钮的内容区域填充背景色；某些 LAF 默认是 false。
        button.setContentAreaFilled(true);
        // 去掉点击后残留的虚线焦点框，保持外观干净。
        button.setFocusPainted(false);
        // 鼠标移到按钮上时显示手型光标。
        button.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        // 外层用传入的颜色画 1 像素边框，内层用 EmptyBorder 撑出
        // 6/10 像素的内边距；两者组合成按钮的最终边框。
        button.setBorder(new CompoundBorder(new LineBorder(background),
                new EmptyBorder(6, 10, 6, 10)));
        return button;
    }

    // ------------------------------------------------------------------
    // 服务生命周期
    // ------------------------------------------------------------------

    /**
     * 创建配置、启动 HTTP 服务，并初始化监控器、二维码和 admin 密码。
     *
     * <p>调用链：Config.create(...) → new Server(cfg, this::log) →
     * server.start() → new Monitor(...) → 刷新二维码/密码框。this::log
     * 是方法引用，把 Server 的日志回调接到本窗口的 log(String)。</p>
     *
     * <p>副作用：占用监听端口、可能在项目根目录写出 qr.png、可能重置
     * admin 密码。必须在 EDT 中调用。</p>
     *
     * @throws IOException 端口被占用、没有监听权限、配置文件无法创建等
     */
    private void startServer() throws IOException {
        // 工厂方法：把路径、端口、监听地址、限速等参数组装成 Config，
        // 同时创建 data 目录。!noResetAdmin 表示“是否重置 admin 密码”：
        // 默认 noResetAdmin=false，所以通常会重置并生成新密码。
        Config cfg = Config.create(projectDir, shareRoot, port, host, limitKbps,
                !noResetAdmin, qrEnabled);
        // 创建 HTTP 服务。第二个参数是 Consumer<String> 日志回调；
        // this::log 是方法引用，等价于 message -> this.log(message)，
        // 这样 Server 在工作线程里产生的日志会进入本窗口的日志区。
        // Server 构造器会绑定端口，失败时抛 IOException。
        server = new Server(cfg, this::log);
        // 启动 HTTP 服务器和线程池。start() 本身很快返回，
        // 真正的请求处理在 Server 内部的工作线程中进行。
        server.start();
        // 探测本机局域网 IPv4 地址；探测失败时 Config 会返回回环地址。
        // 这个地址用于拼接访问 URL，也传给 Monitor 用于显示。
        lanIp = Config.getLanIp();
        // 创建资源采样器：绑定 Server（读取连接数/流量）、共享目录
        // （读取磁盘剩余空间）和本机 IP。Monitor 自身不启动线程，
        // 由 refreshAll() 每秒主动调用 sample()。
        monitor = new Monitor(server, shareRoot, lanIp);
        // 用实际监听端口拼出访问地址。server.port() 可能不同于构造参数
        // （例如传入 0 让系统分配），所以这里必须使用 server.port()。
        baseUrl = "http://" + lanIp + ":" + server.port() + "/";
        // 取得本次启动生成的 admin 初始密码；若沿用旧密码则返回 null。
        adminPassword = server.initialAdminPassword();
        // 枚举本机网卡，返回“名称 + IP + MAC”的可读字符串列表。
        // List<String> 是泛型：列表元素只能是字符串。
        List<String> nics = Config.networkInterfaces();
        // String.join(分隔符, 集合) 把多行网卡信息拼成一行；
        // 列表为空时返回空字符串，后续会显示“未检测到可用网络接口”。
        networkSummary = String.join("  |  ", nics);
        // Swing 的 tooltip 支持简单 HTML：<html> 开头、<br> 换行。
        // 把普通空格替换成 &nbsp;（不换行空格），否则 HTML 会合并连续空格，
        // 导致网卡信息的对齐被破坏。
        networkTooltip = "<html>" + String.join("<br>", nics).replace(" ", "&nbsp;")
                + "</html>";
        // 把新密码写进文本框，并启用/禁用复制按钮。
        // 然后生成二维码（false 表示不重新生成 token，只渲染当前 token），
        // 最后向日志区写一条启动信息。
        updateAdminField();
        refreshQr(false);
        log("管理控制台已启动，共享目录：" + shareRoot);
        // 两个分支：非 null 说明本次生成了新密码；null 说明沿用旧密码。
        // 只有生成新密码时才提示用户去左侧面板查看。
        if (adminPassword != null) {
            log("已生成 admin 初始密码，请查看左侧“管理员初始密码”面板");
        } else {
            log("admin 账户沿用上次设置的密码（未重置）");
        }
        // 根据启动参数决定提示语：开启时打印扫码登录 URL，
        // 关闭时说明是 --no-qr 导致的。
        if (qrEnabled) {
            log("扫码免密登录已开启：" + server.qrLoginUrl());
        } else {
            log("二维码登录已关闭（--no-qr）");
        }
    }

    /**
     * 响应头部的“启动服务/停止服务”按钮。
     *
     * <p>server != null 表示服务正在运行：先弹确认框，用户确认后停止；
     * server == null 表示已停止：尝试重新启动。启动失败（IOException）
     * 会记录日志并弹窗提示，最常见的原因是端口被占用。</p>
     */
    private void toggleServer() {
        // 分支一：服务正在运行，走“停止”流程。
        if (server != null) {
            // showConfirmDialog 是模态对话框：会阻塞当前 EDT 事件，直到用户
            // 点击“是/否”。返回值是 JOptionPane.YES_OPTION 或 NO_OPTION；
            // 字符串里的 \n 会在对话框中换行。
            int r = JOptionPane.showConfirmDialog(this,
                    "确定停止文件共享服务吗？\n当前所有设备连接会中断。",
                    "停止服务", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            // 用户选择“否”（或直接关闭对话框）时立即返回，服务保持运行；
            // 只有明确选择 YES 才继续停止。
            if (r != JOptionPane.YES_OPTION) {
                return;
            }
            // 停止服务后立即刷新界面，让状态、按钮和指标同步变化；
            // return 防止继续执行下面的“启动”分支。
            stopServer();
            refreshAll();
            return;
        }
        // 分支二：服务当前为 null，尝试启动。
        // startServer() 声明了 throws IOException，所以必须用 try/catch 处理；
        // 成功后刷新界面，失败则进入 catch。
        try {
            startServer();
            refreshAll();
        // 捕获启动失败：先在日志区记录异常信息，再弹窗告诉用户
        // 最常见的原因是端口被占用，建议去“服务设置”换端口。
        } catch (IOException e) {
            log("启动失败：" + e.getMessage());
            // showMessageDialog 只显示信息和一个“确定”按钮；
            // 这里把异常 message 一起显示，便于定位问题。
            JOptionPane.showMessageDialog(this,
                    "启动失败：" + e.getMessage()
                            + "\n\n端口可能被占用，请在“服务设置”里换一个端口。",
                    "启动失败", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 停止服务并清理界面状态。
     *
     * <p>server.stop() 会关闭 HTTP 服务、线程池和设备缓存；随后把
     * server 置 null，表示“已停止”。monitor.setServer(null) 让采样器
     * 不再引用旧 Server。最后清空密码/二维码，并把按钮改回“启动服务”。</p>
     */
    private void stopServer() {
        // 只有在服务存在时才停止；重复调用 stopServer() 是安全的。
        if (server != null) {
            // Server.stop() 是 synchronized 的，内部会关闭 HttpServer、
            // 线程池和设备表；置 null 后，refreshAll() 会走“已停止”分支。
            server.stop();
            server = null;
        }
        // 让 Monitor 解除对旧 Server 的引用，并把流量基准清零；
        // Monitor 对象本身保留，下次启动时重新绑定。
        if (monitor != null) {
            monitor.setServer(null);
        }
        // 状态标签改成红色“已停止”，按钮文字改成“启动服务”。
        statusLabel.setText("已停止");
        statusLabel.setForeground(RED);
        startStopBtn.setText("启动服务");
        // 清空密码与二维码，刷新设备表（此时应为空）和按钮状态。
        adminPassword = null;
        updateAdminField();
        refreshQr(false);
        refreshDeviceTable();
        updateActionButtons();
    }

    /**
     * 应用新的共享目录、端口和限速，并重启服务。
     *
     * <p>如果服务正在运行，会先弹确认框；用户取消时直接返回，
     * 三个字段都不会改变。确认后先 stopServer()，再更新字段并
     * startServer()。新端口可能已被占用，因此启动放在 try/catch 中。</p>
     *
     * @param newRoot 新的共享根目录（调用方已校验为存在的目录）
     * @param newPort 新端口（调用方已校验在 1~65535）
     * @param newLimit 新限速，单位 KB/s，0 表示不限速
     */
    private void restartServer(Path newRoot, int newPort, int newLimit) {
        // 服务运行中才需要确认；已停止时直接应用新设置。
        if (server != null) {
            int r = JOptionPane.showConfirmDialog(this,
                    "修改设置会重启服务，当前连接会短暂中断。继续吗？",
                    "重启服务", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            // 用户取消：直接返回，保留原来的目录/端口/限速。
            // 用户确认：先停止旧服务，再更新字段。
            if (r != JOptionPane.YES_OPTION) {
                return;
            }
            stopServer();
        }
        // 更新本窗口保存的运行参数；下一次 startServer() 会用它们
        // 重新创建 Config 和 Server。
        shareRoot = newRoot;
        port = newPort;
        limitKbps = newLimit;
        // 用新参数启动；若端口被占用等导致失败，只记录并弹窗，
        // 此时服务保持停止状态（旧服务已经关闭）。
        try {
            startServer();
            refreshAll();
        } catch (IOException e) {
            log("重启失败：" + e.getMessage());
            JOptionPane.showMessageDialog(this, "重启失败：" + e.getMessage(),
                    "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 退出程序：确认 → 停止定时器 → 停止服务 → 释放窗口 → 结束 JVM。
     *
     * <p>由 windowClosing 调用；因为窗口关闭被设置为 DO_NOTHING_ON_CLOSE，
     * 所以所有退出逻辑都集中在这里。用户取消时直接 return，程序继续运行。</p>
     */
    private void exitApp() {
        // 服务运行中才需要二次确认，避免误关窗口导致别人正在传输的文件中断。
        if (server != null) {
            int r = JOptionPane.showConfirmDialog(this,
                    "服务正在运行，确定退出管理控制台并停止服务吗？",
                    "退出", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
            // 用户选择“否”：不退出，窗口继续保持运行。
            if (r != JOptionPane.YES_OPTION) {
                return;
            }
        }
        // 先停止 Swing Timer，防止退出过程中还有刷新任务排队。
        if (refreshTimer != null) {
            // stop() 只停止后续触发，已经排队的回调仍可能执行一次；
            // 但随后会停服务并退出 JVM，影响可以忽略。
            refreshTimer.stop();
        }
        // 停止 HTTP 服务，释放窗口占用的原生资源（dispose），
        // 最后以状态码 0 结束整个 JVM 进程。
        // System.exit 会终止所有非守护线程，确保进程不会残留。
        stopServer();
        dispose();
        System.exit(0);
    }

    // ------------------------------------------------------------------
    // 周期刷新
    // ------------------------------------------------------------------

    /**
     * 刷新整个界面。通常由 Swing Timer 每秒在 EDT 上调用一次；
     * 服务启动、停止或重启后也会手动调用一次，以便立即更新。
     *
     * <p>流程：服务未启动 → 清空指标并显示“已停止”；否则先采样，
     * 再更新 4 张指标卡、地址/时长/状态、运行状态文本，最后刷新
     * 设备表和按钮状态。</p>
     *
     * <p>性能注意：sample() 和 getLanIpQuick() 都是本地调用，不做
     * 外网探测，避免阻塞 EDT。真正的网络 I/O 在 Server 的工作线程中。</p>
     */
    private void refreshAll() {
        // 服务未启动（或启动到一半失败）时的“空状态”分支：
        // 清空曲线和文本，按钮改成“启动服务”，然后直接返回。
        // 使用 || 短路：server 为 null 时不会再去访问 monitor。
        if (server == null || monitor == null) {
            // 把四张卡片和状态文本恢复为占位符“-”。
            resetMetrics();
            statusLabel.setText("已停止");
            statusLabel.setForeground(RED);
            startStopBtn.setText("启动服务");
            refreshDeviceTable();
            updateActionButtons();
            return;
        }
        // 采样一次，返回一个 Sample 快照对象；s 的字段都是 public，
        // 后面直接 s.systemCpuPercent、s.memUsed 这样读取。
        // 采样本身不加锁，读到的是“某一瞬间”的近似值。
        Monitor.Sample s = monitor.sample();

        // 不阻塞界面线程：只做网卡枚举（毫秒级），不做外网探测。
        // 快速探测局域网 IP（只枚举网卡，毫秒级）。可能返回 null，
        // 表示这次没有找到合适的 IPv4 地址。
        String quickIp = Config.getLanIpQuick();
        // 两个条件同时满足才更新：探测到了地址，且和上次不同。
        // 相等时什么都不做；为 null 时保留旧地址，避免界面闪烁。
        if (quickIp != null && !quickIp.equals(lanIp)) {
            lanIp = quickIp;
            log("检测到本机局域网地址变化：" + lanIp);
        }
        // 地址可能因 DHCP 变化，每次刷新都重新拼接；
        // 末尾的 / 不能省略，否则浏览器的相对路径解析会出错。
        baseUrl = "http://" + lanIp + ":" + server.port() + "/";

        // cpuCard.update(主数值, 副标题, 0~1 的曲线值)。
        // systemCpuPercent 是 0~100 的百分比；-1 表示系统不支持，
        // 除以 100 后用 Math.max/min 夹到 [0,1]，-1 会变成 0。
        cpuCard.update(Monitor.fmtPercent(s.systemCpuPercent),
                "进程 " + Monitor.fmtPercent(s.processCpuPercent),
                Math.max(0, Math.min(1, s.systemCpuPercent / 100.0)));
        // 内存卡片：主数值“已用 / 总量”，副标题包含使用率和 JVM 堆。
        // String.format(Locale.ROOT, ...) 保证小数点是 . 而不是逗号。
        memCard.update(Monitor.fmtBytes(s.memUsed) + " / " + Monitor.fmtBytes(s.memTotal),
                String.format(Locale.ROOT, "已用 %.1f%%  |  JVM 堆 %s",
                        s.memoryPercent() * 100, Monitor.fmtBytes(s.heapUsed)),
                s.memoryPercent());
        // 网络卡片：主数值是当前下载/上传速率；
        // 曲线归一化用“总速率 / 5MB/s”，超过 5MB/s 就按满格显示。
        netCard.update("下载 " + Monitor.fmtRate(s.netInRate)
                        + "   上传 " + Monitor.fmtRate(s.netOutRate),
                "累计 下 " + Monitor.fmtBytes(s.netInTotal)
                        + "  |  上 " + Monitor.fmtBytes(s.netOutTotal),
                Math.min(1, (s.netInRate + s.netOutRate) / (5 * 1024 * 1024.0)));
        // 磁盘卡片：主数值是剩余空间，副标题是总量和使用率。
        diskCard.update("剩余 " + Monitor.fmtBytes(s.diskFree),
                "总 " + Monitor.fmtBytes(s.diskTotal)
                        + String.format(Locale.ROOT, "  |  已用 %.1f%%",
                        s.diskUsedPercent() * 100),
                s.diskUsedPercent());

        // formatDuration 返回长度为 2 的字符串数组：
        // [0] 是 HH:MM:SS，[1] 是“共 x 年 x 月 x 日”（不足一天时为空串）。
        // sessionSeconds 是本次运行时长，totalSeconds 是历史累计时长。
        String[] usage = Auth.formatDuration(server.usage.sessionSeconds());
        String[] total = Auth.formatDuration(server.usage.totalSeconds());
        // 只有满 24 小时才会有日历串；有就加括号拼在后面，没有就是空串。
        String cal = !usage[1].isEmpty() ? " (" + usage[1] + ")" : "";

        // 服务正常时的状态文字和颜色；按钮改成“停止服务”。
        statusLabel.setText("运行中");
        statusLabel.setForeground(GREEN);
        startStopBtn.setText("停止服务");
        urlLabel.setText(baseUrl);
        rootLabel.setText(shareRoot.toString());
        ipLabel.setText(lanIp + "  |  监听 " + host + ":" + port);
        // 时长标签：本次运行时长 + 可选的日历串，再接累计时长。
        // 末尾再用三元运算符决定累计部分是否附带日历串。
        usageLabel.setText("本次 " + usage[0] + cal + "   |   累计 " + total[0]
                + (total[1].isEmpty() ? "" : " (" + total[1] + ")"));

        // StringBuilder 是可变的字符序列，适合多次 append 拼接长文本；
        // 比在循环里用 + 拼接更高效（不会产生大量临时 String）。
        StringBuilder info = new StringBuilder();
        // 链式调用：每次 append 都返回 this，所以可以连续 .append(...)。
        // 第一行：会话数、在线设备数 / 设备总数，末尾加换行符。
        info.append("会话：").append(s.sessions)
                .append("    在线设备：").append(s.devicesOnline)
                .append(" / ").append(s.devicesTotal).append('\n');
        info.append("线程：").append(s.threads)
                .append("    JVM 堆：").append(Monitor.fmtBytes(s.heapUsed))
                .append(" / ").append(Monitor.fmtBytes(s.heapMax)).append('\n');
        info.append("运行：").append(Monitor.fmtUptime(s.uptimeMs))
                .append("    采样：每 1 秒").append('\n');
        // 有网卡摘要时显示（超过 90 个字符就截断并加 ...）；
        // 没有时显示“未检测到可用网络接口”。
        // substring(0, 90) 不会越界，因为前面已经判断 length() > 90。
        if (!networkSummary.isEmpty()) {
            String nics = networkSummary.length() > 90
                    ? networkSummary.substring(0, 90) + "..." : networkSummary;
            info.append("网卡：").append(nics);
        } else {
            info.append("网卡：未检测到可用网络接口");
        }
        // toString() 把 StringBuilder 转成普通 String，再交给 JTextArea。
        infoArea.setText(info.toString());
        // 把光标移到开头，保证用户看到第一行而不是最后一行。
        infoArea.setCaretPosition(0);
        // 鼠标悬停在 IP 标签上时，显示完整的网卡列表（HTML 换行）。
        ipLabel.setToolTipText(networkTooltip);

        // 最后刷新设备表和按钮状态，让本次采样的设备数立即反映到界面。
        refreshDeviceTable();
        updateActionButtons();
    }

    /**
     * 把所有指标恢复为“未启动”的占位状态。
     *
     * <p>用 null 判断做防御：如果未来在 buildUi() 之前调用 refreshAll()，
     * 这些控件可能还没创建，直接访问会抛 NullPointerException。</p>
     */
    private void resetMetrics() {
        // 四张卡片是一起创建的，检查其中一个即可；
        // 每个 update 都传入 0，清空曲线（下一次启动重新累积）。
        if (cpuCard != null) {
            cpuCard.update("-", "服务未启动", 0);
            memCard.update("-", "服务未启动", 0);
            netCard.update("-", "服务未启动", 0);
            diskCard.update("-", "服务未启动", 0);
        }
        // 运行状态文本恢复为三行占位符。
        if (infoArea != null) {
            infoArea.setText("会话：-    在线设备：-\n线程：-    JVM 堆：-\n运行：-    采样：每 1 秒");
        }
        // 访问地址和服务时长也恢复为“-”。
        if (urlLabel != null) {
            urlLabel.setText("-");
            usageLabel.setText("-");
        }
    }

    /**
     * 从 server.devices 取设备快照并填入表格，同时尽量保持原来的选中设备。
     *
     * <p>服务停止时填入空列表。刷新后调用 updateActionButtons()，
     * 因为选中行可能已经消失。整个过程在 EDT 中执行，表格模型不需要同步。</p>
     */
    private void refreshDeviceTable() {
        // 界面还没搭建完成时直接返回；Timer 可能早于 buildUi() 触发。
        if (tableModel == null) {
            return;
        }
        // 先记住当前选中设备的 IP。变量名与方法名相同是合法的：
        // 局部变量会遮蔽同名方法，但右侧的 selectedIp() 仍然调用方法。
        String selectedIp = selectedIp();
        // 服务停止：用 List.of() 创建一个空的只读列表，清空表格。
        if (server == null) {
            tableModel.setRows(List.of());
        } else {
            // snapshot() 返回当前设备的快照列表；setRows 会复制一份并
            // 触发 fireTableDataChanged()，让 JTable 重新绘制。
            tableModel.setRows(server.devices.snapshot());
        }
        // 如果之前有选中设备，尝试在新列表中找回同一 IP 的行。
        // 从 0 遍历到最后一行；找到就选中并 break，遍历结束仍未找到
        // 就保持无选中状态（设备可能已经离线被清理）。
        if (selectedIp != null) {
            // 逐行扫描新表格，寻找与 selectedIp 相同的设备；
            // 一旦找到就恢复选中并 break，找不到则保持无选中。
            for (int i = 0; i < tableModel.getRowCount(); i++) {
                // 用 equals 比较字符串内容（不能用 ==，== 比较的是引用）。
                if (selectedIp.equals(tableModel.ipAt(i))) {
                    // 选中第 i 行（起始行和结束行相同），然后立即结束循环。
                    deviceTable.setRowSelectionInterval(i, i);
                    break;
                }
            }
        }
        updateActionButtons();
    }

    /**
     * 根据当前选中的设备，刷新“暂停/禁用/断开/清理离线”按钮的可用状态和文字。
     *
     * <p>暂停/禁用/断开在没有选中设备时禁用，选中后按设备状态分别判断；
     * “清理离线”不看选中行，只看服务是否存在以及是否还有设备记录。
     * 本方法只改界面，不修改设备数据。</p>
     */
    private void updateActionButtons() {
        // 控件尚未创建时的防御性返回。
        if (pauseBtn == null) {
            return;
        }
        // 通过选中行的 IP 找到对应的 Device 对象；可能为 null。
        Devices.Device device = selectedDevice();
        // has 表示“是否有选中设备”。后面的 && 会利用短路特性：
        // has 为 false 时不会继续访问 device.state / device.username，
        // 从而避免 NullPointerException。
        boolean has = device != null;
        // 是否处于暂停状态；枚举用 == 比较即可（每个枚举常量唯一）。
        boolean paused = has && device.state == Devices.State.PAUSED;
        // 是否处于禁用状态。禁用设备不能暂停，所以下面要排除。
        boolean disabled = has && device.state == Devices.State.DISABLED;
        // 暂停按钮：有选中且未被禁用时可用；文字随当前状态变化。
        pauseBtn.setEnabled(has && !disabled);
        pauseBtn.setText(paused ? "恢复" : "暂停");
        // 禁用按钮：只要选中了设备就可用；文字在“禁用/启用”之间切换。
        disableBtn.setEnabled(has);
        disableBtn.setText(disabled ? "启用" : "禁用");
        // 断开按钮：只有选中设备当前登录了用户才有意义；
        // 游客或未登录时禁用。短路保证 device 非 null 才访问 username。
        disconnectBtn.setEnabled(has && !device.username.isEmpty());
        // 清理离线：服务存在且至少有一条设备记录时才可用；
        // 真正点击后 Devices.removeOffline() 会返回实际删除的条数。
        removeOfflineBtn.setEnabled(server != null && server.devices.size() > 0);
    }

    // ------------------------------------------------------------------
    // 设备操作
    // ------------------------------------------------------------------

    /**
     * 返回当前选中行的设备 IP。
     *
     * @return 选中行的 IP；没有选中行或表格未创建时返回 null
     */
    private String selectedIp() {
        // 表格还没有创建时不存在“选中行”，直接返回 null。
        if (deviceTable == null) {
            return null;
        }
        // getSelectedRow() 返回第一个选中行的索引；没有选中时返回 -1。
        int row = deviceTable.getSelectedRow();
        // 三元运算符：row < 0 返回 null，否则让模型把行号换算成 IP。
        return row < 0 ? null : tableModel.ipAt(row);
    }

    /**
     * 返回当前选中行对应的 Device 对象。
     *
     * @return 设备对象；没有选中、服务未启动或 IP 已不存在时返回 null
     */
    private Devices.Device selectedDevice() {
        // 先取选中 IP；再通过 server.devices.get(ip) 查设备表。
        // 用 || 短路避免在 ip 或 server 为 null 时继续调用。
        String ip = selectedIp();
        return ip == null || server == null ? null : server.devices.get(ip);
    }

    /**
     * 在“暂停”和“恢复”之间切换选中设备。
     *
     * <p>暂停只是让服务端临时拒绝该设备的请求，不会注销会话；
     * 禁用状态的设备不允许暂停（需要先启用）。</p>
     */
    private void togglePause() {
        Devices.Device d = selectedDevice();
        // 没有选中设备、服务已停止，或设备已被禁用：都不做任何操作。
        // 这里分两个 if 是为了让“禁用优先”的规则更清晰。
        if (d == null || server == null) {
            return;
        }
        // 已禁用的设备不能单独“暂停”：必须先启用，再决定是否暂停。
        if (d.state == Devices.State.DISABLED) {
            return;
        }
        // 目标状态：当前是 PAUSED 就恢复为 ACTIVE，否则改为 PAUSED。
        Devices.State target = d.state == Devices.State.PAUSED
                ? Devices.State.ACTIVE : Devices.State.PAUSED;
        // 通过 IP 修改设备状态；Devices 内部使用并发容器，
        // 因此 HTTP 工作线程下一次请求就能看到新状态。
        server.devices.setState(d.ip, target);
        // 根据目标状态选择日志动词，再拼上设备名和 IP。
        log((target == Devices.State.PAUSED ? "已暂停设备：" : "已恢复设备：")
                + d.displayName() + " (" + d.ip + ")");
        refreshDeviceTable();
    }

    /**
     * 在“禁用”和“启用”之间切换选中设备。
     *
     * <p>从未禁用 → 已禁用：先弹确认框（会注销所有会话），确认后
     * setState(DISABLED) 并 revokeByIp。从已禁用 → 启用：直接恢复为
     * ACTIVE，不恢复之前被注销的会话。</p>
     */
    private void toggleDisable() {
        Devices.Device d = selectedDevice();
        // 没有选中设备或服务已停止：没有可操作的对象，直接返回。
        if (d == null || server == null) {
            return;
        }
        // 分支一：当前不是禁用状态，准备执行“禁用”。
        // 禁用影响较大，必须先让用户确认。
        if (d.state != Devices.State.DISABLED) {
            // 对话框文字明确说明两个后果：无法访问 + 会话被注销。
            int r = JOptionPane.showConfirmDialog(this,
                    "禁用后该设备将无法访问页面和文件，且会注销其所有会话。\n确定禁用 "
                            + d.displayName() + " (" + d.ip + ") 吗？",
                    "禁用设备", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            // 用户取消：保持原状态。确认后先改状态，再注销该 IP 的会话；
            // revokeByIp 返回被注销的会话数量，用于日志。
            if (r != JOptionPane.YES_OPTION) {
                return;
            }
            server.devices.setState(d.ip, Devices.State.DISABLED);
            // 注销会话后，该设备即使持有旧 Cookie 也无法继续访问。
            int n = server.auth.sessions.revokeByIp(d.ip);
            log("已禁用设备：" + d.displayName() + " (" + d.ip + ")，注销会话 " + n + " 个");
        } else {
            // 分支二：当前已禁用，点击后恢复为 ACTIVE（正常）状态。
            // 注意：这里不会自动恢复之前被注销的登录会话，用户需要重新登录。
            server.devices.setState(d.ip, Devices.State.ACTIVE);
            log("已启用设备：" + d.displayName() + " (" + d.ip + ")");
        }
        refreshDeviceTable();
    }

    /**
     * 断开选中设备的登录会话：注销该 IP 的所有会话，并清除设备上的用户信息。
     *
     * <p>设备记录本身保留，状态不变；用户下次访问需要重新登录或扫码。</p>
     */
    private void disconnectSelected() {
        Devices.Device d = selectedDevice();
        // 没有选中设备或服务已停止：无法断开，直接返回。
        if (d == null || server == null) {
            return;
        }
        // 二次确认：断开后该设备需要重新登录或重新扫码。
        int r = JOptionPane.showConfirmDialog(this,
                "断开 " + d.displayName() + " (" + d.ip + ") 的登录会话？\n"
                        + "该设备需要重新登录或重新扫码。",
                "断开连接", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE);
        // 用户取消则直接返回；确认后注销该 IP 的所有会话。
        if (r != JOptionPane.YES_OPTION) {
            return;
        }
        int n = server.auth.sessions.revokeByIp(d.ip);
        // 把设备记录上的用户名/角色清空，表格中的“用户”列会变成“-”。
        server.devices.clearUser(d.ip, null);
        log("已断开设备：" + d.displayName() + " (" + d.ip + ")，注销会话 " + n + " 个");
        refreshDeviceTable();
    }

    /**
     * 删除所有“离线”的设备记录，并刷新表格。
     *
     * <p>是否离线由 Devices 根据最后活动时间判断；本方法只负责调用
     * 和显示删除条数。</p>
     */
    private void removeOffline() {
        // 服务未启动时没有设备表可清理，直接返回；
        // 否则调用 Devices.removeOffline()，返回值是删除的记录数。
        if (server == null) {
            return;
        }
        int n = server.devices.removeOffline();
        log("已清理离线设备记录 " + n + " 条");
        refreshDeviceTable();
    }

    /**
     * 弹窗显示选中设备的完整信息（只读文本区域）。
     *
     * <p>使用 Java 15 的文本块（text block）拼出多行模板，再用
     * String.formatted(...) 按顺序填入占位符。文本块会自动去掉
     * 每行公共的前导缩进，因此显示时不会带一大片空白。</p>
     */
    private void showDeviceDetails() {
        // 没有选中设备时什么都不做；详情内容全部来自这个 Device 快照。
        Devices.Device d = selectedDevice();
        // 没有选中设备时没有详情可显示，直接返回。
        if (d == null) {
            return;
        }
        // 三个双引号开始文本块：其中的换行、缩进都会被保留（公共缩进被去掉）。
        // %s 表示字符串占位符，%d 表示整数占位符；末尾的 .formatted(...)
        // 按出现顺序把参数填进去。相比用 + 拼接，这种写法更易读。
        String text = """
                设备名：%s
                IP 地址：%s
                MAC 地址：%s
                状态：%s
                在线：%s
                当前用户：%s（%s）
                请求次数：%d
                下载流量：%s
                上传流量：%s
                首次访问：%s
                最后访问：%s
                User-Agent：
                %s
                """.formatted(
                // 前五个参数：设备名、IP、MAC、状态文字、是否在线。
                // online() 返回 boolean，用三元运算符转成“是/否”。
                d.displayName(), d.ip, d.mac, d.state.label, d.online() ? "是" : "否",
                d.username.isEmpty() ? "-" : d.username,
                // 用户名/角色为空时显示“-”；requests 是 AtomicLong，
                // get() 读取当前累计请求数。
                d.role.isEmpty() ? "-" : d.role, d.requests.get(),
                // bytesOut/bytesIn 也是 AtomicLong，单位字节；
                // fmtBytes 会转成 KB/MB/GB 等易读单位。
                Monitor.fmtBytes(d.bytesOut.get()), Monitor.fmtBytes(d.bytesIn.get()),
                timeText(d.firstSeen), timeText(d.lastSeen), d.userAgent);
        // 用只读 JTextArea 显示多行文本；JLabel 不适合显示大段可滚动内容。
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        // 等宽字体让“字段名：值”对齐，User-Agent 也更容易阅读。
        area.setFont(MONO);
        area.setBackground(CARD);
        area.setForeground(TEXT);
        // 文本与对话框边缘留 8 像素。
        area.setBorder(new EmptyBorder(8, 8, 8, 8));
        // 包一层滚动面板，User-Agent 很长时可以滚动查看。
        JScrollPane scroll = new JScrollPane(area);
        // 对话框内容的首选大小；JOptionPane 会据此计算弹窗尺寸。
        scroll.setPreferredSize(new Dimension(560, 320));
        JOptionPane.showMessageDialog(this, scroll, "设备详情", JOptionPane.INFORMATION_MESSAGE);
    }

    // ------------------------------------------------------------------
    // QR / 管理员 / 设置
    // ------------------------------------------------------------------

    /**
     * 刷新二维码区域，分三种情况处理。
     *
     * <ul>
     *   <li>服务未启动：清空图片，显示“服务未启动”；</li>
     *   <li>服务已启动但二维码关闭：显示“已关闭”提示；</li>
     *   <li>正常：按当前 token 生成/重画二维码，并保存 qr.png。</li>
     * </ul>
     *
     * @param regenerate true 表示先让服务端生成新 token（旧码立即失效）；
     *                   false 表示只按当前 token 重画，不改变登录有效性
     *
     * <p>副作用：更新 qrImageLabel / qrUrlLabel，可能写出 projectDir/qr.png。</p>
     */
    private void refreshQr(boolean regenerate) {
        // 情况一：服务未启动。清空缓存的二维码图片，并更新两个控件。
        // 这里对 qrImageLabel/qrUrlLabel 做 null 判断，是为了兼容
        // “服务启动失败但界面已部分创建”的情况。
        if (server == null) {
            qrImage = null;
            // 标签可能尚未创建；不存在就跳过，避免空指针。
            if (qrImageLabel != null) {
                qrImageLabel.setIcon(null);
                qrImageLabel.setText("服务未启动");
            }
            // 同理，URL 文本框也可能尚未创建。
            if (qrUrlLabel != null) {
                qrUrlLabel.setText("-");
            }
            return;
        }
        // 情况二：服务在启动时带了 --no-qr，二维码功能被关闭。
        // 不需要生成图片，只显示提示，并告诉用户如何重新开启。
        if (!server.qr.enabled()) {
            qrImage = null;
            qrImageLabel.setIcon(null);
            qrImageLabel.setText("<html><center>二维码登录<br>已关闭</center></html>");
            qrUrlLabel.setText("-（启动时去掉 --no-qr 可开启）");
            return;
        }
        // 情况三：二维码功能正常。若调用方要求刷新，先让服务端
        // 生成新 token；旧二维码中的 token 立即失效。
        if (regenerate) {
            server.qr.regenerate();
            log("二维码已刷新，旧二维码立即失效");
        }
        // 把当前 token 拼成完整 URL（包含主机、端口和 token 参数）。
        String url = server.qrLoginUrl();
        // 调用 QrCode.render 把 URL 画成 300×300 的 BufferedImage。
        // 如果 classpath 中没有 ZXing 库，render 会返回 null。
        qrImage = QrCode.render(url, 300);
        // 生成失败分支：清空图标，显示可操作的错误提示，并写日志。
        if (qrImage == null) {
            qrImageLabel.setIcon(null);
            qrImageLabel.setText("<html><center>无法生成二维码<br>请检查 lib/zxing-core-*.jar</center></html>");
            log("二维码生成失败：未找到 ZXing 库或编码异常");
        // 生成成功分支：先清空占位文字，再设置缩放后的图标。
        } else {
            qrImageLabel.setText("");
            // getScaledInstance(144, 144, SCALE_SMOOTH) 生成平滑缩放版本；
            // ImageIcon 把 java.awt.Image 包装成 Swing 可显示的图标。
            // 这里只缩小显示，不改变 qrImage 本身的 300×300 尺寸。
            qrImageLabel.setIcon(new ImageIcon(qrImage.getScaledInstance(
                    144, 144, java.awt.Image.SCALE_SMOOTH)));
            // Path.resolve 把文件名拼到项目根目录后面；
            // 这样无论程序从哪个目录启动，二维码都保存到固定位置。
            Path qrPath = projectDir.resolve("qr.png");
            // 保存成功返回 true；失败（磁盘只读/被占用）返回 false，
            // 此时不写“已保存”日志，但界面上的二维码仍然可用。
            if (QrCode.savePng(qrImage, qrPath)) {
                log("二维码已保存：" + qrPath);
            }
        }
        qrUrlLabel.setText(url);
        // 把完整 URL 也放进悬停提示，方便用户核对 token。
        qrUrlLabel.setToolTipText(url);
    }

    /**
     * 打开“放大二维码”对话框，显示 420×420 的大图。
     *
     * <p>JDialog 的第三个参数 false 表示“非模态”：对话框打开后，
     * 用户仍然可以操作主窗口。二维码直接复用内存中的 qrImage，
     * 不会重新请求 token。</p>
     */
    private void showQrDialog() {
        // 没有二维码（服务停止、功能关闭或生成失败）时只提示，不打开空对话框。
        if (qrImage == null) {
            JOptionPane.showMessageDialog(this, "当前没有可用的二维码。",
                    "二维码", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // JDialog(owner, title, modal)：owner 用于居中/层级，false 表示非模态。
        JDialog dialog = new JDialog(this, "扫码免密登录", false);
        // 对话框内部：中间大图，底部 URL 和提示；组件间距 10 像素。
        dialog.setLayout(new BorderLayout(10, 10));
        // 420×420 平滑缩放；白色背景 + 10 像素留白保证扫码识别率。
        JLabel image = new JLabel(new ImageIcon(qrImage.getScaledInstance(
                420, 420, java.awt.Image.SCALE_SMOOTH)), SwingConstants.CENTER);
        image.setOpaque(true);
        image.setBackground(Color.WHITE);
        image.setBorder(new EmptyBorder(10, 10, 10, 10));
        // 防御性写法：正常情况下打开对话框时 server 非 null；
        // 若刚停止服务，则显示空字符串而不是抛 NullPointerException。
        JLabel url = new JLabel(server == null ? "" : server.qrLoginUrl());
        url.setForeground(CYAN);
        url.setBorder(new EmptyBorder(0, 12, 0, 12));
        // 操作提示：告诉用户用手机相机或微信扫码即可。
        JLabel hint = new JLabel("用手机相机 / 微信扫一扫，扫码后无需输入账号密码");
        hint.setForeground(DIM);
        hint.setBorder(new EmptyBorder(0, 12, 10, 12));
        dialog.add(image, BorderLayout.CENTER);
        // 底部区域：URL 在上，提示在下。
        JPanel south = new JPanel(new BorderLayout());
        south.setBackground(PANEL);
        south.add(url, BorderLayout.NORTH);
        south.add(hint, BorderLayout.SOUTH);
        dialog.add(south, BorderLayout.SOUTH);
        dialog.setSize(500, 560);
        // 相对主窗口居中；参数 this 是 ConsoleFrame（JFrame）。
        dialog.setLocationRelativeTo(this);
        // 非模态对话框的 setVisible(true) 会立即返回，不阻塞主窗口事件。
        dialog.setVisible(true);
    }

    /**
     * 根据服务状态和 adminPassword 更新密码框与复制/重置按钮。
     *
     * <p>三种情况：控件未创建（直接返回）、服务未启动（两个按钮禁用）、
     * 服务运行中（有新密码则可复制，否则提示沿用旧密码并禁止复制）。</p>
     */
    private void updateAdminField() {
        // 界面尚未搭建完成时的防御性返回。
        if (adminPwdField == null) {
            return;
        }
        // 服务未启动：密码框显示“服务未启动”，复制和重置都不可用。
        if (server == null) {
            adminPwdField.setText("服务未启动");
            copyAdminBtn.setEnabled(false);
            resetAdminBtn.setEnabled(false);
            return;
        }
        // 服务运行中：允许重置密码。
        resetAdminBtn.setEnabled(true);
        // 本次确实生成了新密码：显示出来并允许复制。
        // 前面的 != null 排除 null；isBlank() 再判断空串或只有空白字符。
        if (adminPassword != null && !adminPassword.isBlank()) {
            adminPwdField.setText(adminPassword);
            copyAdminBtn.setEnabled(true);
        // 没有新密码：显示说明文字，并禁用复制按钮；
        // 这样用户不会误以为这里显示的是可用密码。
        } else {
            adminPwdField.setText("（沿用上次设置的密码）");
            copyAdminBtn.setEnabled(false);
        }
    }

    /**
     * 重置 admin 初始密码。
     *
     * <p>先弹确认框（重置会让旧初始密码失效），确认后调用
     * Server.resetAdminPassword()，把新密码写回密码框并记录日志。</p>
     */
    private void resetAdminPassword() {
        // 服务未启动时没有可重置的账户，直接返回；
        // 服务运行中才弹确认框。
        if (server == null) {
            return;
        }
        int r = JOptionPane.showConfirmDialog(this,
                "重置后会生成新的 admin 初始密码，并在登录后强制修改。继续吗？",
                "重置管理员密码", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        // 用户取消则保持原密码；确认后由服务端生成新密码并返回。
        if (r != JOptionPane.YES_OPTION) {
            return;
        }
        // 返回值是新的初始密码；服务端同时会把它标记为“首次登录必须修改”。
        adminPassword = server.resetAdminPassword();
        updateAdminField();
        log("admin 初始密码已重置，请复制新的密码");
    }

    /**
     * 用系统默认浏览器打开本机访问地址。
     *
     * <p>先检查 Desktop 能力和 BROWSE 动作是否受支持；不支持或打开
     * 失败时，退化为把 URL 复制到剪贴板，保证用户仍能手动访问。</p>
     */
    private void openWeb() {
        // 服务未启动时没有 URL 可打开，直接返回。
        // 后面用 try/catch 包住，因为浏览器调用可能抛 IOException/
        // UnsupportedOperationException/SecurityException 等。
        if (server == null) {
            return;
        }
        try {
            // 两个条件：当前平台支持 Desktop API，且支持 BROWSE（浏览）动作。
            // 第二个判断不能省：某些无桌面环境支持 Desktop 类但不支持浏览。
            if (Desktop.isDesktopSupported()
                    && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                // localUrl() 返回 http://127.0.0.1:端口/，只适合在本机打开；
                // URI.create 把字符串转成 URI，browse 交给默认浏览器。
                Desktop.getDesktop().browse(URI.create(server.localUrl()));
            // 不支持浏览器时退化为复制地址。
            } else {
                copyToClipboard(server.localUrl(), "访问地址");
            }
        // 打开过程中出现任何异常（没有默认浏览器、权限不足等），
        // 同样退化为复制地址，避免程序报错或卡住。
        } catch (Exception e) {
            copyToClipboard(server.localUrl(), "访问地址");
        }
    }

    /**
     * 把文本写入系统剪贴板。
     *
     * @param text 要复制的文本；null、空白或以全角括号开头的占位文字会被忽略
     * @param what 日志里的说明，例如“扫码链接”“管理员密码”
     */
    private void copyToClipboard(String text, String what) {
        // 过滤无效内容：null、空串/全空格，以及“（沿用上次设置的密码）”
        // 这类占位提示文字。
        if (text == null || text.isBlank() || text.startsWith("（")) {
            return;
        }
        try {
            // getSystemClipboard() 取得操作系统剪贴板；
            // setContents(Transferable, owner) 用 StringSelection 包装字符串。
            // owner 传 null 表示本程序不关心剪贴板内容后续是否被替换。
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(text), null);
            // 只记录“复制了什么类型”，不要把密码本身写进日志。
            log("已复制" + what + "到剪贴板");
        // 某些环境（无图形界面、剪贴板被占用）可能失败；
        // 这里只记录日志，不影响其他功能。
        } catch (Exception e) {
            log("复制失败：" + e.getMessage());
        }
    }

    /**
     * 控制台入口：选择要共享的磁盘或文件夹，确认后立即切换并重启服务。
     *
     * <p>对话框支持“下拉选择磁盘 + 手动输入路径 + 浏览文件夹”。点击确定后
     * 在一个 while 循环里校验：路径非空、格式合法、确实是目录、且与当前
     * 目录不同；任何一项失败都会提示并重新显示表单。校验通过后调用
     * restartServer(...)，副作用是服务短暂中断。</p>
     */
    private void chooseShareRoot() {
        // 文本框预填当前共享目录，42 是“列数”提示，实际宽度由布局决定。
        JTextField pathField = new JTextField(shareRoot.toString(), 42);
        // JComboBox<String> 是泛型下拉框，元素类型为 String。
        // 选择磁盘后触发 ActionListener：drivePath 会把“C:\ [100 GB]”
        // 这类显示文本还原成纯路径；drive 为 null 时保持文本框内容不变。
        JComboBox<String> driveBox = driveComboBox();
        driveBox.addActionListener(e -> {
            String drive = drivePath(driveBox.getSelectedItem());
            // 能解析出纯路径时才覆盖输入框；解析失败时保留用户已输入的内容。
            if (drive != null) {
                pathField.setText(drive);
            }
        });
        // “浏览文件夹”按钮：打开系统目录选择器。
        JButton browse = new JButton("浏览文件夹...");
        // 系统 LAF 的按钮背景是浅色，显式把文字设为黑色以保证对比度。
        browse.setForeground(Color.BLACK);
        // 点击后以当前文本框内容为起始目录；chosen 为 null 表示用户取消。
        browse.addActionListener(e -> {
            File chosen = chooseDirectory(pathField.getText().trim());
            // 用户选中了目录才更新文本框；取消时保持不变。
            if (chosen != null) {
                pathField.setText(chosen.getAbsolutePath());
            }
        });

        // GridBagLayout 是最灵活的布局：通过约束对象精确控制每个组件的
        // 行列、对齐、拉伸权重，适合“标签 + 输入框 + 按钮”的表单。
        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(PANEL);
        GridBagConstraints c = new GridBagConstraints();
        // GridBagConstraints 是 GridBagLayout 的“约束”：
        // insets 是组件四周的外边距（上/左/下/右），这里各 6 像素。
        // anchor=WEST 表示格子比组件大时靠西（左）对齐；
        // fill=HORIZONTAL 表示组件在水平方向填满格子。
        c.insets = new Insets(6, 6, 6, 6);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        c.gridy = 0;
        c.gridx = 0;
        c.weightx = 0;
        // 第 0 行第 0 列：标签。weightx=0 表示这一列不参与额外宽度分配。
        form.add(formLabel("选择磁盘："), c);
        c.gridx = 1;
        c.weightx = 1;
        // 第 0 行第 1 列：下拉框。weightx=1 表示窗口变宽时由这一列吸收新增空间。
        form.add(driveBox, c);

        c.gridy = 1;
        c.gridx = 0;
        c.weightx = 0;
        // 第 1 行：标签、路径输入框、浏览按钮。
        form.add(formLabel("共享路径："), c);
        // 路径输入框占据可伸缩的中间列。
        c.gridx = 1;
        c.weightx = 1;
        form.add(pathField, c);
        c.gridx = 2;
        c.weightx = 0;
        // 浏览按钮在第 1 行第 2 列，weightx=0 保持自然宽度。
        form.add(browse, c);

        c.gridy = 2;
        c.gridx = 0;
        c.gridwidth = 3;
        // gridwidth=3 让提示横跨三列；HTML 的 <br> 用来换行。
        // 字符串里的反斜杠需要写成 \\ 才是真正的单个反斜杠。
        JLabel hint = formLabel("<html>可以直接输入任意路径（例如 E:\\ 或 D:\\资料），"
                + "也可以先选磁盘再浏览文件夹。<br>"
                + "保存后服务会自动重启，手机端刷新页面即可看到新的共享内容。</html>");
        form.add(hint, c);

        // 校验循环：只要输入不合法就 continue，重新弹出同一个表单；
        // 用户取消或输入合法时通过 return 退出，因此循环没有普通出口。
        // showConfirmDialog 返回 OK_OPTION 或 CANCEL_OPTION（关闭窗口也算取消）。
        while (true) {
            int result = JOptionPane.showConfirmDialog(this, form, "选择共享目录",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            // 用户点“取消”或关闭对话框：直接退出，不修改共享目录。
            if (result != JOptionPane.OK_OPTION) {
                return;
            }
            // trim() 去掉首尾空格，避免用户不小心输入空格导致路径无效。
            String text = pathField.getText().trim();
            // 空输入：提示后 continue，回到 while 顶部重新显示表单。
            if (text.isEmpty()) {
                JOptionPane.showMessageDialog(this, "请输入或选择一个目录。",
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // Path.of 解析路径字符串，格式非法时抛 InvalidPathException；
            // toAbsolutePath 把相对路径转成绝对路径（基于当前工作目录）；
            // normalize 去掉多余的 . 和 ..，得到规范形式。
            Path newRoot;
            try {
                newRoot = Path.of(text).toAbsolutePath().normalize();
            } catch (Exception e) {
                // 捕获路径解析异常：提示用户并 continue，不退出对话框。
                JOptionPane.showMessageDialog(this, "路径格式不正确：" + text,
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 路径存在但不是目录（或根本不存在）：提示后 continue。
            if (!Files.isDirectory(newRoot)) {
                JOptionPane.showMessageDialog(this, "该文件夹不存在：" + newRoot,
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 新旧目录相同：不需要重启服务，只记录日志并返回。
            if (newRoot.equals(shareRoot)) {
                log("共享目录未变化：" + newRoot);
                return;
            }
            // 目录确实变化：保留当前端口和限速，只替换共享目录并重启。
            restartServer(newRoot, port, limitKbps);
            return;
        }
    }

    /**
     * 创建表单里统一风格的标签。
     *
     * @param text 标签文字，可包含简单 HTML
     * @return 主文字色、UI_FONT 字体的 JLabel
     */
    private static JLabel formLabel(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(TEXT);
        label.setFont(UI_FONT);
        return label;
    }

    /**
     * 列出本机所有磁盘（含容量），用于在控制台里直接选择要共享的磁盘。
     *
     * @return 填充了“盘符 [容量]”文本的下拉框；没有磁盘时包含一个占位项
     */
    private static JComboBox<String> driveComboBox() {
        // ArrayList 是可动态扩容的数组列表；先收集磁盘显示文本。
        List<String> items = new ArrayList<>();
        // File.listRoots() 返回本机所有文件系统根：Windows 是 C:\、D:\ 等，
        // Unix 通常是 /。增强 for 逐个处理，直到数组遍历完。
        for (File root : File.listRoots()) {
            // 总容量，单位字节；不可访问的驱动器可能返回 0。
            long total = root.getTotalSpace();
            // 容量大于 0 时在路径后附加易读容量；否则只显示路径。
            // 三元运算符避免对 0 容量调用 fmtBytes 产生误导。
            items.add(total > 0
                    ? root.getPath() + "  [" + Monitor.fmtBytes(total) + "]"
                    : root.getPath());
        }
        // 一个磁盘都没检测到（极少见）时放一个占位项，避免空下拉框。
        if (items.isEmpty()) {
            items.add("(未检测到磁盘)");
        }
        // JComboBox 的构造器接受数组；toArray(new String[0]) 把 List
        // 转成 String[]，传入长度为 0 的数组只是告诉 JVM 目标类型。
        return new JComboBox<>(items.toArray(new String[0]));
    }

    /**
     * 从下拉框的显示文本中还原出纯磁盘路径。
     *
     * <p>显示文本可能形如“C:\  [100 GB]”，本方法截掉“  [”之后的部分；
     * 没有容量后缀时原样返回。</p>
     *
     * @param item 下拉框选中项，可能为 null
     * @return 纯路径；item 为 null 时返回 null
     */
    private static String drivePath(Object item) {
        // 下拉框尚未选中任何项时返回 null，调用方会保持原文本不变。
        if (item == null) {
            return null;
        }
        String text = item.toString();
        // 查找容量后缀的起始位置（两个空格 + 左方括号）。
        int index = text.indexOf("  [");
        // index > 0 说明找到了后缀，截取前半段；否则整段都是路径。
        return index > 0 ? text.substring(0, index) : text;
    }

    /**
     * 弹出系统目录选择器，让用户选择一个文件夹。
     *
     * @param start 起始目录（通常是输入框当前内容），无效时忽略
     * @return 选中的目录；用户取消时返回 null
     */
    private File chooseDirectory(String start) {
        // JFileChooser 是 Swing 的标准文件/目录选择对话框。
        JFileChooser chooser = new JFileChooser();
        // 只允许选择目录，不能选择文件。
        chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        // 一次只能选一个目录（共享根目录只有一个）。
        chooser.setMultiSelectionEnabled(false);
        // 关闭“所有文件”过滤器，避免用户误以为可以选文件。
        chooser.setAcceptAllFileFilterUsed(false);
        chooser.setDialogTitle("选择要共享的文件夹");
        // 尝试把起始路径设为当前目录；start 可能为空或非法，
        // 因此用 try/catch 包住，异常时保持文件选择器的默认目录。
        try {
            File dir = new File(start);
            // 起始路径确实是目录时才设为当前目录；否则保持默认位置。
            if (dir.isDirectory()) {
                chooser.setCurrentDirectory(dir);
            }
        } catch (Exception ignored) {
            // 起始路径无效时使用文件选择器默认目录
        }
        // showOpenDialog 是模态的：阻塞直到用户选择或取消；
        // 返回 APPROVE_OPTION 表示点了“打开/确定”。
        if (chooser.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            // getSelectedFile() 返回用户选中的目录（File 对象）。
            return chooser.getSelectedFile();
        }
        return null;
    }

    /**
     * 打开“服务设置”对话框：修改共享目录、端口和限速。
     *
     * <p>表单使用 GridBagLayout 逐行摆放。点击确定后依次校验路径、
     * 数字格式、目录是否存在、端口范围；任何一项不合法都会弹提示并
     * 重新显示表单。全部通过后调用 restartServer(...) 应用新设置。</p>
     */
    private void showSettings() {
        // 三个输入框分别预填当前值；String.valueOf 把 int 转成字符串。
        JTextField rootField = new JTextField(shareRoot.toString(), 34);
        // 端口输入框 8 列宽，足够显示 5 位端口号。
        JTextField portField = new JTextField(String.valueOf(port), 8);
        // 限速输入框，单位 KB/s；0 表示不限速。
        JTextField limitField = new JTextField(String.valueOf(limitKbps), 8);
        JComboBox<String> driveBox = driveComboBox();
        // 选择磁盘时把纯路径写入“共享目录”输入框；用户仍可手动修改。
        driveBox.addActionListener(e -> {
            String drive = drivePath(driveBox.getSelectedItem());
            // 能解析出纯路径时才覆盖输入框；解析失败时保留原内容。
            if (drive != null) {
                rootField.setText(drive);
            }
        });
        // 浏览按钮：以当前目录输入框内容为起点选择文件夹。
        JButton choose = new JButton("浏览文件夹...");
        choose.setForeground(Color.BLACK);
        choose.addActionListener(e -> {
            File chosen = chooseDirectory(rootField.getText().trim());
            // 用户选中了目录才更新输入框；取消时保持不变。
            if (chosen != null) {
                rootField.setText(chosen.getAbsolutePath());
            }
        });

        JPanel form = new JPanel(new GridBagLayout());
        form.setBackground(PANEL);
        GridBagConstraints c = new GridBagConstraints();
        // GridBagLayout 的约束：四周各 5 像素间距；
        // 其余设置（WEST 对齐、HORIZONTAL 拉伸）与选择目录对话框相同。
        c.insets = new Insets(5, 5, 5, 5);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.gridx = 0;
        c.gridy = 0;
        // 第 0 行：磁盘下拉框。
        form.add(formLabel("共享磁盘："), c);
        c.gridx = 1;
        c.weightx = 1;
        // 下拉框在中间列，weightx=1 让它随窗口变宽。
        form.add(driveBox, c);
        c.gridx = 2;
        c.weightx = 0;
        c.gridy = 1;
        c.gridx = 0;
        // 第 1 行：共享目录输入框 + 浏览按钮。
        form.add(formLabel("共享目录："), c);
        c.gridx = 1;
        c.weightx = 1;
        // 目录输入框占中间可伸缩列。
        form.add(rootField, c);
        c.gridx = 2;
        c.weightx = 0;
        // 浏览按钮在最右列，保持自然宽度。
        form.add(choose, c);
        c.gridx = 0;
        c.gridy = 2;
        // 第 2 行：端口输入框和范围提示。
        form.add(formLabel("端口："), c);
        c.gridx = 1;
        // 端口输入框在中间列。
        form.add(portField, c);
        c.gridx = 2;
        // 端口合法范围提示；0 虽然能表示“自动分配”，但这里不允许用户输入。
        form.add(formLabel("（1~65535）"), c);
        c.gridx = 0;
        c.gridy = 3;
        // 第 3 行：限速输入框和说明。
        form.add(formLabel("限速 KB/s："), c);
        c.gridx = 1;
        // 限速输入框在中间列。
        form.add(limitField, c);
        c.gridx = 2;
        // 0 是特殊值，表示不做限速。
        form.add(formLabel("（0 = 不限速）"), c);
        c.gridx = 0;
        c.gridy = 4;
        c.gridwidth = 3;
        // 最后一行说明：修改会重启服务，默认模式下 admin 密码会重新生成。
        JLabel note = formLabel("<html>修改共享目录/端口会重启服务。"
                + "admin 密码在默认模式下会重新生成。</html>");
        note.setForeground(DIM);
        note.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
        form.add(note, c);

        // 校验循环：取消则 return；任何一项校验失败则 continue 重填。
        while (true) {
            int result = JOptionPane.showConfirmDialog(this, form, "服务设置",
                    JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            // 用户点“取消”或关闭对话框：直接退出，不应用任何修改。
            if (result != JOptionPane.OK_OPTION) {
                return;
            }
            Path newRoot;
            try {
                // 解析并规范化共享目录；Path.of 可能抛 InvalidPathException。
                newRoot = Path.of(rootField.getText().trim()).toAbsolutePath().normalize();
            } catch (Exception e) {
                // 路径格式错误：提示后 continue，保留用户已填的其他内容。
                JOptionPane.showMessageDialog(this, "共享目录路径格式不正确。",
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 一次 try 解析两个整数：Integer.parseInt 遇到非数字会抛
            // NumberFormatException，统一在下面的 catch 中处理。
            // Math.max(0, ...) 把负数限速夹到 0（不限速）。
            int newPort;
            int newLimit;
            try {
                newPort = Integer.parseInt(portField.getText().trim());
                newLimit = Math.max(0, Integer.parseInt(limitField.getText().trim()));
            // 端口或限速不是合法整数：提示后 continue。
            } catch (NumberFormatException e) {
                JOptionPane.showMessageDialog(this, "端口和限速必须是数字。",
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 目录不存在：提示后 continue。
            if (!Files.isDirectory(newRoot)) {
                JOptionPane.showMessageDialog(this, "共享目录不存在：" + newRoot,
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 端口必须在 1~65535 之间；0 会让服务器随机分配，不适合这里。
            if (newPort < 1 || newPort > 65535) {
                JOptionPane.showMessageDialog(this, "端口必须在 1~65535 之间。",
                        "输入错误", JOptionPane.ERROR_MESSAGE);
                continue;
            }
            // 全部校验通过：应用新设置并重启服务，然后结束对话框。
            restartServer(newRoot, newPort, newLimit);
            return;
        }
    }

    // ------------------------------------------------------------------
    // 日志与工具
    // ------------------------------------------------------------------

    /**
     * 线程安全的日志入口。
     *
     * <p>HTTP 工作线程也会调用本方法，而 Swing 组件只能在 EDT 中修改。
     * 因此：已经在 EDT 上 → 直接 appendLog；否则用 invokeLater 把
     * appendLog 排到 EDT 的事件队列尾部。message 被 lambda 捕获，
     * 它必须是“事实上 final”的（方法参数不会再被赋值，满足要求）。</p>
     *
     * @param message 日志正文，不含时间戳；时间戳由 appendLog 添加
     */
    private void log(String message) {
        // 分支一：当前线程就是 EDT（按钮回调、Timer 回调等），
        // 可以直接操作 JTextArea；分支二：来自 Server 的工作线程，
        // 必须把任务投递回 EDT，否则 Swing 的行为未定义。
        if (SwingUtilities.isEventDispatchThread()) {
            appendLog(message);
        } else {
            // invokeLater 不会等待任务执行，而是立即返回；
            // 真正的 appendLog 会在 EDT 处理完当前事件后执行。
            SwingUtilities.invokeLater(() -> appendLog(message));
        }
    }

    /**
     * 在 EDT 中把一行日志追加到 logArea，并限制总行数。
     *
     * <p>由 log() 调用；不要在非 EDT 线程直接调用。超过 500 行时
     * 删除最旧的一行，防止日志区无限增长占用内存。</p>
     *
     * @param message 日志正文
     */
    private void appendLog(String message) {
        // 界面尚未创建完成时直接返回（例如启动早期就产生日志）。
        if (logArea == null) {
            return;
        }
        // 每次新建 SimpleDateFormat：它不是线程安全的，复用可能产生
        // 错乱结果。HH 是 24 小时制，mm 是分钟，ss 是秒。
        String time = new SimpleDateFormat("HH:mm:ss").format(new Date());
        // 在日志正文前加“ [时:分:秒] ”，末尾加换行；
        // JTextArea 不会自动给每条 append 加换行。
        logArea.append("[" + time + "] " + message + "\n");
        // 维护行数计数器，用于判断是否超过上限。
        logLines++;
        // 超过 500 行：找到第一行末尾的换行符，把从下一行开始的文本
        // 重新设回 JTextArea，相当于删除最旧的一行。
        if (logLines > 500) {
            // getText() 会复制整个文档内容；500 行规模很小，开销可接受。
            String text = logArea.getText();
            // indexOf 返回第一个换行符的下标；没有换行时返回 -1。
            int cut = text.indexOf('\n');
            // 只有确实找到换行符时才截取，避免 substring(0) 之类的边界问题。
            if (cut >= 0) {
                logArea.setText(text.substring(cut + 1));
            }
            // 删掉一行后计数器也要减一，保持与实际行数一致。
            logLines--;
        }
        // 把光标移到文档末尾，JTextArea 会自动滚动到最新一行。
        logArea.setCaretPosition(logArea.getDocument().getLength());
    }

    /**
     * 把毫秒时间戳格式化为“yyyy-MM-dd HH:mm:ss”。
     *
     * @param millis 自 1970-01-01 00:00:00 UTC 起的毫秒数
     * @return 本地时区的日期时间字符串
     */
    private static String timeText(long millis) {
        // new Date(millis) 把毫秒数转成 Date；SimpleDateFormat 再按
        // 默认时区和地区格式化。yyyy 是四位年份，MM 是月份，dd 是日。
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(millis));
    }

    /**
     * 把时间戳转换成相对时间文字。
     *
     * <p>规则：小于 5 秒“刚刚”；小于 60 秒“N 秒前”；小于 1 小时
     * “N 分钟前”；小于 1 天“N 小时前”；更早则显示“MM-dd HH:mm”。
     * 边界都是“小于”，例如正好 60 秒会显示“1 分钟前”。</p>
     *
     * @param millis 事件发生的毫秒时间戳
     * @return 适合表格显示的短文本
     */
    private static String relativeTime(long millis) {
        // 当前时间减去事件时间得到毫秒差；Math.max(0, ...) 防止
        // 设备时钟略快导致负数。除以 1000 是整数除法，得到秒数。
        long diff = Math.max(0, System.currentTimeMillis() - millis) / 1000;
        // 5 秒以内显示“刚刚”，避免频繁跳动的“0 秒前/1 秒前”。
        if (diff < 5) {
            return "刚刚";
        }
        // 5~59 秒：显示秒数；60 秒及以上进入下一分支。
        if (diff < 60) {
            return diff + " 秒前";
        }
        // 1~59 分钟：diff / 60 取整得到分钟数。
        if (diff < 3600) {
            return (diff / 60) + " 分钟前";
        }
        // 1~23 小时：diff / 3600 取整得到小时数；86400 是一天的秒数。
        if (diff < 86400) {
            return (diff / 3600) + " 小时前";
        }
        // 超过一天：显示月-日和时分，不再显示“N 天前”，避免数字过大。
        return new SimpleDateFormat("MM-dd HH:mm").format(new Date(millis));
    }

    // ------------------------------------------------------------------
    // 设备表格模型 / 渲染器
    // ------------------------------------------------------------------

    /**
     * 设备表格的数据模型。
     *
     * <p>AbstractTableModel 已经帮我们管理 TableModelListener，子类只需
     * 提供行数、列数、列名和单元格值。rows 保存的是一份设备快照，
     * 不是 Devices 内部的实时集合。所有方法都只在 EDT 中调用，
     * 因此不需要额外同步。</p>
     */
    private static final class DeviceTableModel extends AbstractTableModel {
        /** 9 个列名；数组下标必须与 getValueAt 的 case 编号一一对应。 */
        private static final String[] COLUMNS = {
                "设备名", "IP 地址", "MAC 地址", "状态", "用户",
                "下载", "上传", "请求", "最后活动"
        };
        /** 当前表格行对应的设备列表；setRows 会用新列表整体替换它。 */
        private List<Devices.Device> rows = new ArrayList<>();

        /**
         * 用新的设备列表替换表格内容。
         *
         * @param devices 设备快照；方法内部会再复制一份，防止外部修改
         */
        void setRows(List<Devices.Device> devices) {
            // 防御性复制：即使调用方之后修改自己的 List，表格数据也不受影响。
            // ArrayList 的构造器会按顺序复制所有元素。
            rows = new ArrayList<>(devices);
            // 通知所有监听器“整个表的数据都变了”，JTable 会重新计算行数并重绘。
            fireTableDataChanged();
        }

        /**
         * 返回指定行的设备 IP。
         *
         * @param row 行号，从 0 开始
         * @return 该行的 IP；行号越界时返回 null
         */
        String ipAt(int row) {
            // 先检查下界和上界，再调用 get，避免 IndexOutOfBoundsException。
            return row >= 0 && row < rows.size() ? rows.get(row).ip : null;
        }

        /** @return 当前设备数量，JTable 用它决定要画多少行。 */
        @Override
        public int getRowCount() {
            return rows.size();
        }

        /** @return 列数，等于 COLUMNS 数组长度。 */
        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        /**
         * 返回列名，JTable 用它绘制表头。
         *
         * @param column 列号，从 0 开始；JTable 会保证在有效范围内
         * @return 对应列名
         */
        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        /**
         * 返回单元格显示值。JTable 每次绘制单元格时都会调用它。
         *
         * @param rowIndex 行号（0 开始）
         * @param columnIndex 列号（0 开始）
         * @return 任意 Object；表格会调用其 toString() 或交给渲染器处理
         */
        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            // 先按行号取出设备对象，后面每个 case 都从它读取不同字段。
            Devices.Device d = rows.get(rowIndex);
            // switch 表达式（Java 14+）：每个 case 用 -> 直接给出值，
            // 不会像老式 switch 那样“贯穿”到下一个 case；
            // 整个 switch 的结果作为方法返回值。default 保证所有列都有值。
            return switch (columnIndex) {
                // 第 0 列：设备显示名（可能是主机名、UA 推断名或 IP）。
                case 0 -> d.displayName();
                // 第 1 列：IP 地址（设备表的唯一键）。
                case 1 -> d.ip;
                // 第 2 列：MAC 地址；解析完成前可能是“解析中”。
                case 2 -> d.mac;
                // 状态列返回枚举常量自带的 label 文本（如“正常/已暂停/已禁用”）。
                case 3 -> d.state.label;
                // 第 4 列：当前登录用户名；游客/未登录时显示“-”。
                case 4 -> d.username.isEmpty() ? "-" : d.username;
                // 第 5 列：下载流量（服务器发给设备的字节数），
                // AtomicLong.get() 读取累计值，再转成易读单位。
                case 5 -> Monitor.fmtBytes(d.bytesOut.get());
                // 第 6 列：上传流量（设备发给服务器的字节数）。
                case 6 -> Monitor.fmtBytes(d.bytesIn.get());
                // 第 7 列：请求次数；long 用 String.valueOf 转成字符串。
                case 7 -> String.valueOf(d.requests.get());
                // 第 8 列：最后活动时间，显示成“刚刚 / N 分钟前”等。
                case 8 -> relativeTime(d.lastSeen);
                // 兜底：以后新增列但忘了加 case 时显示空串，而不是抛异常。
                default -> "";
            };
        }
    }

    /**
     * 设备表格的单元格渲染器：只负责“怎么画”，不修改数据。
     *
     * <p>DefaultTableCellRenderer 本身继承 JLabel。JTable 会复用同一个
     * 渲染器实例绘制所有单元格，所以每次调用都必须重新设置字体、颜色、
     * 边框等属性，不能假设上一次的状态还在。</p>
     */
    private static final class DeviceCellRenderer extends DefaultTableCellRenderer {
        /**
         * 为一个单元格配置显示组件。
         *
         * @param table 所属表格，可用于读取选中色
         * @param value 单元格的值（getValueAt 的返回值）
         * @param selected 该行是否被选中
         * @param focused 该单元格是否拥有焦点
         * @param row 行号
         * @param column 列号
         * @return 配置好的组件（通常就是渲染器自身）
         */
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value,
                                                       boolean selected, boolean focused,
                                                       int row, int column) {
            // 让父类先设置好文本、选中状态等，再在此基础上改颜色/字体。
            Component c = super.getTableCellRendererComponent(table, value, selected,
                    focused, row, column);
            // 每次重置为基础字体，防止上一格加粗后影响下一格。
            c.setFont(UI_FONT);
            // 单元格左右各留 8 像素内边距。这里的 this（省略）就是渲染器自身，
            // 而 c 也是同一个 JLabel，所以 setBorder 与 c.setBorder 等价。
            setBorder(new EmptyBorder(0, 8, 0, 8));
            // 分支一：选中行使用表格统一的选中背景/前景色；
            // 分支二：未选中行使用斑马纹，并按列做特殊着色。
            if (selected) {
                c.setBackground(table.getSelectionBackground());
                c.setForeground(table.getSelectionForeground());
            } else {
                // row % 2 == 0 为偶数行，用 CARD；奇数行用更暗的 TABLE_ALT。
                c.setBackground(row % 2 == 0 ? CARD : TABLE_ALT);
                c.setForeground(TEXT);
                // 第 3 列是状态列：按文字选择颜色。
                // 已禁用 → 红色；已暂停 → 黄色；其余（正常）→ 绿色。
                if (column == 3) {
                    // value 可能是 null；String.valueOf 会返回 "null"，
                    // 但状态列实际总有值。
                    String state = String.valueOf(value);
                    // 用常量.equals(变量) 的写法，即使 state 为 null 也不会空指针。
                    if ("已禁用".equals(state)) {
                        c.setForeground(RED);
                    } else if ("已暂停".equals(state)) {
                        // 已暂停 → 黄色。
                        c.setForeground(YELLOW);
                    } else {
                        // 其余状态（正常/在线）→ 绿色。
                        c.setForeground(GREEN);
                    }
                } else if (column == 0) {
                    // 第 0 列是设备名：加粗，让用户一眼看到主键。
                    c.setFont(UI_FONT_BOLD);
                } else if (column == 2 || column == 8) {
                    // 第 2 列 MAC、第 8 列最后活动属于次要信息，用 DIM 灰色。
                    c.setForeground(DIM);
                }
            }
            return c;
        }
    }

    // ------------------------------------------------------------------
    // 指标卡片与迷你折线图
    // ------------------------------------------------------------------

    /**
     * 资源指标卡片：上方是标题/主数值/副标题，下方是迷你折线图。
     *
     * <p>buildLeftPanel() 创建 4 个实例（CPU、内存、网络、磁盘），
     * refreshAll() 每秒调用 update(...) 更新数值并追加一个采样点。</p>
     */
    private static final class MetricCard extends JPanel {
        /** 主数值标签（如“45%”“1.2 GB/s”），初始为“-”。 */
        private final JLabel valueLabel = new JLabel("-");
        /** 副标题标签；初始放一个空格，保证没有内容时也占一行高度。 */
        private final JLabel subLabel = new JLabel(" ");
        /** 下方的迷你折线图；构造时创建，之后只追加数据。 */
        private final Sparkline chart;

        /**
         * 创建指标卡片。
         *
         * @param title 卡片标题，如“CPU 占用”
         * @param color 折线颜色，同时决定填充色的色相
         */
        MetricCard(String title, Color color) {
            // 上下结构：head 在上（NORTH），曲线在中（CENTER）。
            setLayout(new BorderLayout(0, 4));
            setBackground(CARD);
            setBorder(new CompoundBorder(new LineBorder(BORDER),
                    new EmptyBorder(8, 10, 6, 10)));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            // 曲线组件只创建一次，后续 update 时复用。
            chart = new Sparkline(color);

            // 标题小字、主数值大字、副标题小字，形成三级信息层次。
            JLabel titleLabel = new JLabel(title);
            titleLabel.setForeground(DIM);
            titleLabel.setFont(UI_FONT.deriveFont(Font.PLAIN, 12f));
            valueLabel.setForeground(TEXT);
            valueLabel.setFont(UI_FONT.deriveFont(Font.BOLD, 18f));
            subLabel.setForeground(DIM);
            subLabel.setFont(UI_FONT.deriveFont(Font.PLAIN, 10.5f));

            JPanel head = new JPanel();
            head.setOpaque(false);
            head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
            // head 使用 BoxLayout(Y_AXIS)，三个标签从上到下排列。
            head.add(titleLabel);
            head.add(valueLabel);
            head.add(subLabel);

            // 文字区固定在上方，曲线占据剩余空间。
            add(head, BorderLayout.NORTH);
            // 曲线放在中央，会随卡片大小自动伸缩。
            add(chart, BorderLayout.CENTER);
            setMinimumSize(new Dimension(130, 150));
            // 最小 130×150、首选 200×160；外层 GridLayout 会按 2×2 分配。
            setPreferredSize(new Dimension(200, 160));
        }

        /**
         * 更新卡片显示并追加一个采样点。
         *
         * @param value 主数值文字
         * @param sub 副标题文字
         * @param normalized 曲线值，约定在 0~1；超出范围会被夹紧
         */
        void update(String value, String sub, double normalized) {
            valueLabel.setText(value);
            subLabel.setText(sub);
            // Math.min(1, x) 限制上限，Math.max(0, ...) 限制下限，
            // 防止异常数据把曲线画到组件外面。
            chart.add(Math.max(0, Math.min(1, normalized)));
        }
    }

    /**
     * 迷你折线图组件：保存最近 60 个 [0,1] 的采样值，并用 Graphics2D
     * 手绘网格、半透明填充、折线和末端圆点。
     *
     * <p>不依赖第三方图表库；所有绘制都在 EDT 的 paintComponent 中完成。
     * values 只在 EDT 中读写，因此使用普通 ArrayDeque 即可。</p>
     */
    private static final class Sparkline extends JPanel {
        /** 图表顶部内边距（像素），避免 100% 的线贴到卡片上边缘。 */
        private static final int PAD_TOP = 8;
        /** 图表底部内边距（像素），避免 0% 的线贴到下边缘。 */
        private static final int PAD_BOTTOM = 8;

        /** 采样值队列：尾部 addLast 新值，头部 removeFirst 旧值，最多 60 个。 */
        private final Deque<Double> values = new ArrayDeque<>();
        /** 折线颜色；填充色由它降低透明度得到。 */
        private final Color color;

        /**
         * @param color 折线颜色
         */
        Sparkline(Color color) {
            this.color = color;
            setOpaque(false);
            setMinimumSize(new Dimension(60, 44));
            setPreferredSize(new Dimension(120, 70));
        }

        /**
         * 追加一个采样值并请求重绘。
         *
         * @param value 约定 0~1；超出范围会被夹紧
         */
        void add(double value) {
            // 队列已满 60 个：先删除最旧的一个，保证总长度不超过 60。
            // 这就是一个简单的“环形缓冲区”。
            if (values.size() >= 60) {
                values.removeFirst();
            }
            // 新值加入尾部，并夹紧到 0~1。
            values.addLast(Math.max(0, Math.min(1, value)));
            // 请求重绘；Swing 会异步在 EDT 上调用 paintComponent，
            // 不会阻塞当前刷新逻辑。
            repaint();
        }

        /**
         * 绘制图表。Swing 会在 EDT 中调用；这里只读取 values，不修改它。
         *
         * @param g Swing 提供的画笔，坐标系原点在组件左上角
         */
        @Override
        protected void paintComponent(java.awt.Graphics g) {
            super.paintComponent(g);
            // 向下转型得到功能更丰富的 Graphics2D；create() 复制一份画笔，
            // 这样修改颜色/线宽不会影响父组件后续的绘制。
            java.awt.Graphics2D g2 = (java.awt.Graphics2D) g.create();
            // try/finally 保证无论是否提前 return，最后都会 dispose 画笔。
            try {
                // 打开抗锯齿，折线不会出现明显锯齿。
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth();
                int h = getHeight();
                // 组件太小（刚创建或窗口最小化）时不画，避免除零/负坐标。
                if (w <= 4 || h <= 4) {
                    return;
                }
                // 图表区域（上下留出内边距，避免 0% / 100% 的线被卡片边缘裁掉）
                // 顶部留白取 8 像素和 h/4 的较小值：组件很矮时留白也变小。
                int top = Math.min(PAD_TOP, h / 4);
                // 底部 y 坐标 = 高度 - 留白；plotHeight 是实际绘图区高度。
                int bottom = h - Math.min(PAD_BOTTOM, h / 4);
                int plotHeight = Math.max(1, bottom - top);

                // 参考网格
                g2.setColor(new Color(148, 163, 184, 55));
                g2.setStroke(new BasicStroke(1f));
                // 画 3 条水平参考线：i=0 顶部、i=1 中间、i=2 底部；
                // y 坐标按 i/2 在 top 和 bottom 之间均分。
                for (int i = 0; i <= 2; i++) {
                    int y = top + plotHeight * i / 2;
                    g2.drawLine(0, y, w - 1, y);
                }

                // 还没有任何采样值：画一行“采样中...”并返回。
                // 此时下面的 xs[0] 等访问会越界，所以必须先返回。
                if (values.isEmpty()) {
                    g2.setColor(new Color(148, 163, 184, 150));
                    g2.setFont(UI_FONT.deriveFont(Font.PLAIN, 11f));
                    g2.drawString("采样中...", 6, top + plotHeight / 2 + 4);
                    return;
                }

                // n 是当前采样点数量（1~60），用于分配 x 坐标。
                int n = values.size();
                double[] xs = new double[n];
                double[] ys = new double[n];
                int idx = 0;
                // 增强 for 按从旧到新的顺序遍历队列；idx 从 0 递增到 n-1。
                // x 均匀分布在左右各留 2 像素的区间内；
                // y 用 bottom - v*plotHeight，因为屏幕 y 轴向下增长。
                // n==1 时没有“间隔”，把唯一点放在最右侧。
                for (double v : values) {
                    xs[idx] = n == 1 ? w - 2.0 : (w - 4.0) * idx / (n - 1) + 2;
                    ys[idx] = bottom - v * plotHeight;
                    idx++;
                }

                // 曲线下方的半透明填充，让图表更醒目
                // Path2D 描述一条路径：先从左下角开始，沿折线走到右上，
                // 再回到右下角并闭合，形成“曲线下方”的填充区域。
                Path2D area = new Path2D.Double();
                area.moveTo(xs[0], bottom);
                // 把每个采样点连到路径上；从 0 开始，包含最后一个点。
                for (int i = 0; i < n; i++) {
                    area.lineTo(xs[i], ys[i]);
                }
                area.lineTo(xs[n - 1], bottom);
                area.closePath();
                g2.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 45));
                // 用带 alpha 的颜色填充区域；45 是透明度（0 全透明，255 不透明）。
                g2.fill(area);

                // 曲线
                // 再建一条只包含折线的路径，用于描边。
                Path2D path = new Path2D.Double();
                path.moveTo(xs[0], ys[0]);
                // 第一个点已经 moveTo，从 i=1 开始 lineTo，避免重复。
                for (int i = 1; i < n; i++) {
                    path.lineTo(xs[i], ys[i]);
                }
                g2.setColor(color);
                // 线宽 2 像素；端点和拐角都用圆头，视觉更柔和。
                g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                // 描边折线。
                g2.draw(path);

                // 末端小圆点
                // 在最后一个采样点画一个直径 6 的圆点；减 3 是为了让圆心
                // 对准坐标，而不是让圆点左上角对准坐标。
                g2.fillOval((int) Math.round(xs[n - 1]) - 3, (int) Math.round(ys[n - 1]) - 3, 6, 6);
            // dispose 释放 Graphics2D 占用的本地资源；必须放在 finally 中。
            } finally {
                g2.dispose();
            }
        }
    }

    // ------------------------------------------------------------------
    // 供 Main 在需要时读取
    // ------------------------------------------------------------------

    /**
     * 返回当前 Server 实例，供 Main 等外部代码在需要时读取。
     *
     * @return 正在运行的 Server；服务已停止时返回 null
     */
    public Server server() {
        return server;
    }
}
