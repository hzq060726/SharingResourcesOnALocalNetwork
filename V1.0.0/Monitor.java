/*
 * 文件：Monitor.java
 * <p>
 * 作用：周期性地采集服务器资源数据（CPU、内存、磁盘、网络、线程、会话），
 * 并把字节数、百分比、运行时长格式化成便于展示的短字符串。
 * <p>
 * 项目位置：位于项目根目录。ConsoleFrame.java 控制台会创建它并周期性调用
 * sample() 刷新状态，TestSuite.java 也会在集成测试中采样一次。采集网络速率时读取
 * Server 累加的字节计数，采集会话/设备数量时读取 Auth.SessionManager 与 Devices。
 * <p>
 * 主要结构概览：
 * <ul>
 *   <li>{@link Monitor.Sample}：一次采样的结果容器（纯数据对象）</li>
 *   <li>{@link #sample()}：执行一次采样，不做循环、不启动线程</li>
 *   <li>fmtBytes / fmtRate / fmtPercent / fmtUptime：只做格式化，不修改采样状态</li>
 * </ul>
 * <p>
 * 阅读提示：本文件涉及 JMX（OperatingSystemMXBean、ThreadMXBean）、Runtime、
 * NIO FileStore、volatile、三元运算符、do-while 和格式化 API，注释会对这些
 * 超出 Java 基础语法的部分逐条说明。
 */
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 资源监控
 * =======================
 * 为管理控制台提供每秒一次的采样数据：
 *   - CPU：系统整体占用 + 本 Java 进程占用（com.sun.management）
 *   - 内存：系统物理内存 + JVM 堆内存
 *   - 网络：本项目 HTTP 服务器实际上传/下载速率（由 Server 累计字节数计算）
 *   - 磁盘：共享目录所在分区的剩余/总空间
 *   - 其它：线程数、会话数、在线设备数、运行时长
 *
 * 说明：Java 标准库没有直接读取“整机网卡字节数”的 API，因此这里展示的是
 * “本项目自己的网络吞吐”。对文件共享服务来说，它比整机流量更有意义。
 * <p>
 * 类职责：保存采样所需的句柄（OS/线程 Bean、Runtime、Server 引用）以及
 * 上一次采样的字节数与时间戳，用它们计算两次采样之间的平均速率。
 * sample() 可能被多个 HTTP 请求线程同时调用：server 字段用 volatile 保证
 * 替换可见；lastIn/lastOut/lastSampleNanos 没有加锁，并发调用时速率可能
 * 出现偏差，但不会破坏对象结构。
 */
public final class Monitor {

    /**
     * 一次资源采样的结果。
     * <p>
     * 这是一个简单的数据载体：字段全部 public，调用方可以直接读取。
     * 每个 Sample 只属于一次采样、不会被多线程共享，因此字段本身无需同步。
     */
    public static final class Sample {
        /** 系统整体 CPU 占用百分比，0~100；-1 表示当前平台无法获取。 */
        public double systemCpuPercent = -1;
        /** 本 Java 进程 CPU 占用百分比，0~100；-1 表示无法获取。 */
        public double processCpuPercent = -1;
        /** 系统已用物理内存，单位字节。 */
        public long memUsed;
        /** 系统物理内存总量，单位字节；0 表示读取失败。 */
        public long memTotal;
        /** 已用交换分区（swap），单位字节。 */
        public long swapUsed;
        /** 交换分区总量，单位字节；0 表示平台不支持。 */
        public long swapTotal;
        /** 当前 JVM 堆已用量，单位字节（totalMemory - freeMemory）。 */
        public long heapUsed;
        /** JVM 堆最大可用量，单位字节（由 -Xmx 决定）。 */
        public long heapMax;
        /** 两次采样之间的平均接收速率，单位字节/秒。 */
        public double netInRate;
        /** 两次采样之间的平均发送速率，单位字节/秒。 */
        public double netOutRate;
        /** 服务启动以来累计接收字节数。 */
        public long netInTotal;
        /** 服务启动以来累计发送字节数。 */
        public long netOutTotal;
        /** 共享目录所在分区可用空间，单位字节。 */
        public long diskFree;
        /** 共享目录所在分区总空间，单位字节。 */
        public long diskTotal;
        /** 当前 JVM 线程数。 */
        public int threads;
        /** 当前有效会话数。 */
        public int sessions;
        /** 当前在线设备数。 */
        public int devicesOnline;
        /** 已登记设备总数。 */
        public int devicesTotal;
        /** JVM 运行时长，单位毫秒。 */
        public long uptimeMs;
        /** 本机对外展示的 IP，默认回环地址。 */
        public String hostIp = "127.0.0.1";

        /**
         * 计算物理内存使用率。
         *
         * @return 0~1 之间的小数；总量未知（小于等于 0）时返回 0
         */
        public double memoryPercent() {
            // 三元运算符先判断分母，防止 memTotal 为 0 时出现 Infinity 或 NaN。
            return memTotal <= 0 ? 0 : (double) memUsed / memTotal;
        }

        /**
         * 计算磁盘使用率。
         *
         * @return 0~1 之间的小数；总量未知（小于等于 0）时返回 0
         */
        public double diskUsedPercent() {
            // 已用比例 = 1 - 可用比例；先转 double，避免整数除法把小数截断。
            return diskTotal <= 0 ? 0 : 1.0 - (double) diskFree / diskTotal;
        }
    }

    /**
     * 操作系统 MXBean 的扩展接口，能读取 CPU 负载、物理内存、swap 等
     * 标准 OperatingSystemMXBean 没有提供的指标。
     */
    private final OperatingSystemMXBean osBean;
    /** 线程 MXBean，用于读取当前 JVM 的线程总数。 */
    private final ThreadMXBean threadBean;
    /** Runtime 对象，用于读取 JVM 堆内存；getRuntime() 返回全局单例。 */
    private final Runtime runtime = Runtime.getRuntime();
    /**
     * 当前要统计网络流量的服务器。
     * volatile：setServer 可能由管理请求线程调用，sample 由监控线程读取，
     * 保证 sample 读到的是完整的引用而不是缓存的旧值。
     */
    private volatile Server server;
    /** 计算磁盘空间时使用的路径（通常是共享目录），采样时会向上寻找存在的父目录。 */
    private Path diskPath;
    /** 对外展示的本机 IP，由 setHostIp 更新。 */
    private String hostIp;

    /** 上一次采样时 Server 的累计接收字节数，用于计算增量。 */
    private long lastIn;
    /** 上一次采样时 Server 的累计发送字节数，用于计算增量。 */
    private long lastOut;
    /** 上一次采样的时间戳（System.nanoTime 的纳秒值），用于计算时间差。 */
    private long lastSampleNanos;

    /**
     * 创建监控器，并记录“初始基线”，使第一次 sample() 的速率从构造时刻算起。
     *
     * @param server   要监控的服务器，可为 null（此时网络速率为 0）
     * @param diskPath 共享目录路径，用于查询磁盘空间
     * @param hostIp   对外展示的本机 IP
     */
    public Monitor(Server server, Path diskPath, String hostIp) {
        // ManagementFactory 是 JMX 的门面类。getOperatingSystemMXBean 的声明返回类型
        // 是 java.lang.management.OperatingSystemMXBean，实际实现通常是
        // com.sun.management 的扩展版本，所以这里向下强制转换以使用扩展方法。
        this.osBean = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        // 线程 Bean 不需要强转，直接取标准接口即可。
        this.threadBean = ManagementFactory.getThreadMXBean();
        this.server = server;
        this.diskPath = diskPath;
        this.hostIp = hostIp;
        // nanoTime 返回单调递增的纳秒数（不受系统时钟校时影响），适合计算时间差。
        this.lastSampleNanos = System.nanoTime();
        if (server != null) {
            // 记录基线字节数；之后用“当前值 - 基线值”得到这段时间的增量。
            lastIn = server.netIn();
            lastOut = server.netOut();
        }
    }

    /**
     * 更换要监控的服务器，并重置速率基线，避免把新旧服务器的累计值相减得出荒谬的速率。
     *
     * @param server 新的服务器；null 表示暂时不监控网络
     */
    public void setServer(Server server) {
        this.server = server;
        // 三元运算符：server 为空时把基线归零，否则读取当前累计值。
        this.lastIn = server == null ? 0 : server.netIn();
        this.lastOut = server == null ? 0 : server.netOut();
        this.lastSampleNanos = System.nanoTime();
    }

    /**
     * 修改查询磁盘空间所用的路径。
     *
     * @param path 新路径；采样时会自动向上寻找第一个存在的目录
     */
    public void setDiskPath(Path path) {
        this.diskPath = path;
    }

    /**
     * 修改对外展示的本机 IP。
     *
     * @param ip 新的 IP 字符串
     */
    public void setHostIp(String ip) {
        this.hostIp = ip;
    }

    /**
     * 读取对外展示的本机 IP。
     *
     * @return 当前 IP 字符串
     */
    public String hostIp() {
        return hostIp;
    }

    /**
     * 读取当前监控的服务器。
     *
     * @return 服务器引用，可能为 null
     */
    public Server server() {
        return server;
    }

    /**
     * 执行一次采样。
     * <p>
     * 该方法不休眠、不启动线程，由调用方按需（例如每秒）调用。
     * 所有平台相关读取都包在 try/catch 中：某一项读取失败只让该项保持
     * 默认值（-1 或 0），不会让整个采样失败。
     *
     * @return 填好数据的新 Sample 对象
     */
    public Sample sample() {
        // 每次采样都创建新对象，避免把上一轮的数据误当成这一轮的结果。
        Sample s = new Sample();
        s.hostIp = hostIp;

        try {
            // getCpuLoad 返回 0~1 的小数；部分平台或首次调用会返回负值表示“未知”。
            double cpu = osBean.getCpuLoad();
            // 负值原样映射为 -1（界面显示“-”），否则乘以 100 变成百分比。
            s.systemCpuPercent = cpu < 0 ? -1 : cpu * 100.0;
        } catch (Exception e) {
            // 某些 JVM 或操作系统不支持该指标，捕获后标记为未知。
            s.systemCpuPercent = -1;
        }
        try {
            // 同上，但只统计本 Java 进程占用的 CPU。
            double pcpu = osBean.getProcessCpuLoad();
            s.processCpuPercent = pcpu < 0 ? -1 : pcpu * 100.0;
        } catch (Exception e) {
            s.processCpuPercent = -1;
        }

        try {
            // 系统物理内存总量与空闲量，单位都是字节。
            s.memTotal = osBean.getTotalMemorySize();
            s.memUsed = s.memTotal - osBean.getFreeMemorySize();
        } catch (Exception e) {
            s.memTotal = 0;
            s.memUsed = 0;
        }
        if (s.memTotal <= 0) {
            // 回退方案：拿不到系统内存时，至少展示 JVM 堆的情况。
            // maxMemory 是堆上限，totalMemory - freeMemory 是当前已用堆。
            s.memTotal = runtime.maxMemory();
            s.memUsed = runtime.totalMemory() - runtime.freeMemory();
        }
        try {
            // Math.max(0, ...) 把“未知”的负值压成 0，避免算出负数使用量。
            s.swapTotal = Math.max(0, osBean.getTotalSwapSpaceSize());
            s.swapUsed = s.swapTotal - Math.max(0, osBean.getFreeSwapSpaceSize());
        } catch (Exception ignored) {
            // 某些平台不支持 swap 查询
        }

        // 单独再读一次堆数据：即使系统内存可用，界面上也同时显示 JVM 堆。
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        long heapMax = runtime.maxMemory();
        s.heapUsed = heapUsed;
        s.heapMax = heapMax;

        // 把 volatile 字段读入局部变量，后续多次使用同一个快照，
        // 避免中途被 setServer 替换，导致总量与速率来自不同服务器。
        Server current = server;
        long in = current == null ? 0 : current.netIn();
        long out = current == null ? 0 : current.netOut();
        long now = System.nanoTime();
        // 计算距上次采样的秒数；下限 0.001 秒用于防止除零或把速率极端放大。
        double seconds = Math.max(0.001, (now - lastSampleNanos) / 1_000_000_000.0);
        if (in >= lastIn) {
            // 计数器只增不减时，差值就是这段时间收到的字节数，再除以秒数得到速率。
            s.netInRate = (in - lastIn) / seconds;
        }
        if (out >= lastOut) {
            // 发送方向同理。
            s.netOutRate = (out - lastOut) / seconds;
        }
        // 若计数器变小（例如服务器重启），对应速率保持默认 0，只更新总量。
        s.netInTotal = in;
        s.netOutTotal = out;
        lastIn = in;
        lastOut = out;
        lastSampleNanos = now;

        try {
            Path path = diskPath;
            // 共享目录可能尚未创建或被删除；向上逐级找第一个存在的路径，
            // 终止条件是 path 变成 null（已经越过根目录）。
            while (path != null && !Files.exists(path)) {
                path = path.getParent();
            }
            // 找到了存在的路径，才查询它所在分区的空间。
            if (path != null) {
                // FileStore 代表一个文件系统分区，可查询总量与可用量。
                FileStore store = Files.getFileStore(path);
                // getUsableSpace 是当前用户实际可用的空间（可能小于空闲空间）。
                s.diskFree = store.getUsableSpace();
                s.diskTotal = store.getTotalSpace();
            }
        } catch (Exception ignored) {
            // 磁盘不可读时显示 0
        }

        // 当前 JVM 的线程总数（包括守护线程）。
        s.threads = threadBean.getThreadCount();
        // RuntimeMXBean 提供 JVM 启动至今的毫秒数。
        s.uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        if (current != null) {
            // 直接读取服务器内部的会话表与设备表，得到实时数量。
            s.sessions = current.auth.sessions.activeCount();
            s.devicesOnline = current.devices.countOnline();
            s.devicesTotal = current.devices.size();
        }
        return s;
    }

    // ------------------------------------------------------------------
    // 格式化
    // ------------------------------------------------------------------

    /**
     * 把字节数格式化为带单位的短字符串，例如 1536 变成 "1.5 KB"。
     *
     * @param n 字节数；负数表示无效值
     * @return 负数返回 "-"；小于 1024 返回 "n B"；否则保留 1 位小数
     *         （数值大于等于 100 时取整）
     */
    public static String fmtBytes(long n) {
        if (n < 0) {
            // 负数是“未知”的约定值，不参与单位换算。
            return "-";
        }
        if (n < 1024) {
            // 不足 1 KB 时直接显示字节，避免出现 "0.5 KB" 这种不直观的结果。
            return n + " B";
        }
        // 单位表：每除一次 1024 就前进一格。
        String[] units = {"KB", "MB", "GB", "TB", "PB"};
        // 先转成 double，后续除法会产生小数而不是整数截断。
        double v = n;
        // i 从 -1 开始，循环体先除再自增，第一次除完后 i 正好是 0（KB）。
        int i = -1;
        do {
            v /= 1024;
            i++;
            // 继续条件：仍然大于等于 1024 且没有超出单位表末尾，防止数组越界。
        } while (v >= 1024 && i < units.length - 1);
        // Locale.ROOT 保证小数点固定为 "."，不受系统区域设置影响（有些地区用逗号）；
        // 数值大于等于 100 时小数位意义不大，用 %.0f 取整，否则用 %.1f 保留 1 位。
        return String.format(Locale.ROOT, v >= 100 ? "%.0f %s" : "%.1f %s", v, units[i]);
    }

    /**
     * 把“每秒字节数”格式化为速率字符串。
     *
     * @param bytesPerSecond 每秒字节数；负数按 0 处理
     * @return 例如 "1.5 MB/s"
     */
    public static String fmtRate(double bytesPerSecond) {
        // 先截断成 long，再复用 fmtBytes；Math.max(0, ...) 防止负速率。
        return fmtBytes((long) Math.max(0, bytesPerSecond)) + "/s";
    }

    /**
     * 把百分比数值格式化为一位小数。
     *
     * @param value 百分比数值（例如 12.34 表示 12.34%）；负数表示未知
     * @return 例如 "12.3%"；未知返回 "-"
     */
    public static String fmtPercent(double value) {
        // 格式串里的 %% 表示输出一个真正的百分号字符。
        return value < 0 ? "-" : String.format(Locale.ROOT, "%.1f%%", value);
    }

    /**
     * 把毫秒数格式化为“天 时:分:秒”或“时:分:秒”。
     *
     * @param millis 运行时长，单位毫秒；负数按 0 处理
     * @return 不足一天返回 HH:MM:SS，超过一天返回“N天 HH:MM:SS”
     */
    public static String fmtUptime(long millis) {
        // 先转成秒；Math.max(0, ...) 防止时钟异常导致负数。
        long total = Math.max(0, millis / 1000);
        // 86400 是一天的秒数；整除得到天数。
        long days = total / 86400;
        // 取余去掉整天的部分，再除以 3600 得到小时。
        long h = (total % 86400) / 3600;
        // 取余去掉整小时的部分，再除以 60 得到分钟。
        long m = (total % 3600) / 60;
        // 对 60 取余就是剩余的秒数。
        long s = total % 60;
        if (days > 0) {
            // %02d 表示至少两位、不足补 0，保证 01:05:09 这种整齐格式。
            return String.format("%d天 %02d:%02d:%02d", days, h, m, s);
        }
        return String.format("%02d:%02d:%02d", h, m, s);
    }
}
