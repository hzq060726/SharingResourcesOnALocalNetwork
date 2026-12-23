/*
 * 文件：Devices.java（设备注册表）
 * ==============================
 *
 * <p>作用：按客户端 IP 为每个访问者建立“设备档案”，记录设备名、MAC、用户名、
 * 在线状态、请求次数和收发字节数，并支持暂停/禁用设备。管理控制台通过本类
 * 展示“谁正在使用这个共享服务”。</p>
 *
 * <p>项目中的位置：位于项目根目录（默认包），属于服务器端的基础设施类。
 * {@code Server} 在每次处理请求时调用 {@code touch(...)}、{@code recordBytes(...)}
 * 更新数据；{@code ConsoleFrame} 调用 {@code snapshot()} 读取并展示；
 * {@code Device.snapshot()} 返回的 Map 最终由 {@code Json} 序列化。</p>
 *
 * <p>主要类与方法概览：</p>
 * <ul>
 *   <li>{@link State}：设备状态枚举（在线 / 暂停 / 禁用）；</li>
 *   <li>{@link Device}：单个设备的可变档案，内部用 volatile + AtomicLong 保证并发安全；</li>
 *   <li>{@code touch/get/recordBytes/attachUser/...}：设备记录的增删改查；</li>
 *   <li>{@code maybeResolve/lookupMac/queryArp/lookupHostname}：异步解析 MAC 与主机名；</li>
 *   <li>{@code normalizeIp/deviceLabel/formatSize}：通用工具方法。</li>
 * </ul>
 *
 * <p>并发说明：设备表使用 ConcurrentHashMap，计数使用 AtomicLong，跨线程可见的
 * 普通字段使用 volatile；耗时的 ARP/DNS 查询交给固定大小线程池，避免阻塞 HTTP
 * 请求线程。</p>
 */

// BufferedReader 提供按行读取的能力，用于读取 arp 命令的输出。
import java.io.BufferedReader;
// InputStreamReader 把字节流按指定字符集解码成字符流。
import java.io.InputStreamReader;
// InetAddress 用于根据 IP 查询主机名（反向 DNS）。
import java.net.InetAddress;
// StandardCharsets 提供 UTF-8、ISO-8859-1 等标准字符集常量。
import java.nio.charset.StandardCharsets;
// Files 用于读取 Linux 的 /proc/net/arp 文件。
import java.nio.file.Files;
// Path 表示文件路径。
import java.nio.file.Path;
// ArrayList 用于复制设备列表、收集地址等。
import java.util.ArrayList;
// Comparator 用于定义设备列表的排序规则。
import java.util.Comparator;
// LinkedHashMap 保持字段插入顺序，便于生成稳定的 JSON。
import java.util.LinkedHashMap;
// List 是有序集合接口。
import java.util.List;
// Locale 用于指定大小写转换和数字格式化的区域，避免受系统语言影响。
import java.util.Locale;
// Map 是键值对集合接口。
import java.util.Map;
// ConcurrentHashMap 是线程安全的哈希表，适合多线程并发读写设备表。
import java.util.concurrent.ConcurrentHashMap;
// ExecutorService 是线程池接口，用 submit 提交异步任务。
import java.util.concurrent.ExecutorService;
// Executors 是创建线程池的工厂类。
import java.util.concurrent.Executors;
// TimeUnit 用于给 waitFor 指定超时单位。
import java.util.concurrent.TimeUnit;
// AtomicLong 提供线程安全的原子计数，避免多线程自增丢失更新。
import java.util.concurrent.atomic.AtomicLong;
// Matcher 是正则表达式的匹配结果对象。
import java.util.regex.Matcher;
// Pattern 是编译后的正则表达式，可重复使用，性能比每次 String.matches 更好。
import java.util.regex.Pattern;

/**
 * 设备注册表（Java 版新增）。
 * =========================
 * 管理控制台需要知道“谁正在使用这个项目”。本类按客户端 IP 建立设备档案：
 *   - 设备名：优先反向 DNS 主机名，否则根据 User-Agent 推断（如“Android · Chrome”）
 *   - MAC 地址：调用系统 ARP 表解析（Windows: arp -a；Linux: /proc/net/arp）
 *   - 流量 / 请求数 / 首次与最后访问时间
 *   - 状态：ACTIVE（正常）、PAUSED（暂停）、DISABLED（禁用）
 *
 * 注意：MAC 解析依赖局域网 ARP 表，手机刚连上 WiFi 时可能暂时显示“解析中…”，
 * 几十秒后会自动刷新。跨路由器的设备可能拿不到 MAC，这是网络协议本身的限制。
 *
 * <p>实现 {@code AutoCloseable} 是为了让本类可以放在 try-with-resources 中，
 * 离开作用域时自动关闭内部线程池。</p>
 */
public final class Devices implements AutoCloseable {

    /**
     * 设备状态枚举。
     *
     * <p>Java 的 enum 本质上是一个固定实例的类，可以带字段和构造器。
     * 这里每个枚举常量都绑定一个中文标签，供界面直接显示。</p>
     */
    public enum State {
        /** 正常在线，允许访问。 */
        ACTIVE("在线"),
        /** 已暂停：通常仍保留连接，但请求会被限制。 */
        PAUSED("已暂停"),
        /** 已禁用：拒绝该设备访问。 */
        DISABLED("已禁用");

        /** 中文显示名称；final 表示枚举创建后不可修改。 */
        public final String label;

        /**
         * 枚举构造器。枚举构造器只能是 private（写不写 private 都一样），
         * 由 JVM 在加载枚举类时为每个常量调用一次。
         *
         * @param label 中文标签
         */
        State(String label) {
            this.label = label;
        }
    }

    /**
     * MAC 地址正则：匹配 AA:BB:CC:DD:EE:FF 或 AA-BB-CC-DD-EE-FF。
     *
     * <p>{@code (?i)} 表示忽略大小写；{@code [0-9a-f]{2}} 表示两位十六进制；
     * {@code ( ... ){5}} 表示前面的“两位十六进制 + 冒号/短横线”重复 5 次；
     * 最后再接两位十六进制，总共 6 组。</p>
     */
    private static final Pattern MAC_PATTERN = Pattern.compile(
            "(?i)([0-9a-f]{2}[:-]){5}[0-9a-f]{2}");
    /** MAC 缓存有效期：60 秒。数字中的下划线只是分隔符，编译后等于 60000。 */
    private static final long MAC_TTL_MS = 60_000;
    /** 主机名解析失败后的重试间隔：5 分钟。 */
    private static final long HOSTNAME_RETRY_MS = 5 * 60_000;
    /** 最后访问时间在 60 秒以内就视为“在线”。 */
    private static final long ONLINE_WINDOW_MS = 60_000;

    /**
     * 设备表：键是规范化后的 IP，值是设备档案。
     * ConcurrentHashMap 的单个操作（get/put/computeIfAbsent）是线程安全的。
     */
    private final ConcurrentHashMap<String, Device> devices = new ConcurrentHashMap<>();
    /** MAC 查询结果缓存：键是 IP，值是 MAC + 查询时间，避免频繁执行 arp 命令。 */
    private final ConcurrentHashMap<String, MacCache> macCache = new ConcurrentHashMap<>();
    /**
     * 解析线程池：固定 2 个线程，专门执行可能阻塞的 ARP/DNS 查询。
     * 第二个参数是 ThreadFactory（函数式接口），用 lambda 创建线程：
     * 给线程起可识别的名字，并设为 daemon（守护线程），
     * 这样主程序退出时它不会阻止 JVM 关闭。
     */
    private final ExecutorService resolver = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "device-resolver");
        t.setDaemon(true);
        return t;
    });

    // ------------------------------------------------------------------
    // 设备模型
    // ------------------------------------------------------------------

    /**
     * 单个设备的档案。
     *
     * <p>为什么字段大量使用 {@code volatile}：设备信息会被 HTTP 请求线程读取、
     * 被解析线程池写入，还可能被界面线程展示。volatile 保证一个线程写入后，
     * 其他线程能立刻看到最新值（可见性），但它不保证“读-改-写”的原子性，
     * 所以计数器另外使用了 AtomicLong。</p>
     */
    public static final class Device {
        /** 设备 IP（已规范化），创建后不变。 */
        public final String ip;
        /** 首次访问时间，毫秒时间戳；final 表示不会修改。 */
        public final long firstSeen;
        /** 最后访问时间，毫秒时间戳；由请求线程持续更新。 */
        public volatile long lastSeen;
        /** 原始 User-Agent 字符串。 */
        public volatile String userAgent = "";
        /** 根据 User-Agent 推断出的设备描述，如“Android 设备 | Chrome”。 */
        public volatile String uaName = "未知设备";
        /** 反向 DNS 得到的主机名；为空时界面改用 uaName。 */
        public volatile String hostname = "";
        /** MAC 地址；“解析中”表示异步查询尚未完成，“未知”表示查不到。 */
        public volatile String mac = "解析中";
        /** 设备状态，默认 ACTIVE。 */
        public volatile State state = State.ACTIVE;
        /** 当前登录的用户名；未登录时为空字符串。 */
        public volatile String username = "";
        /** 当前用户角色，如 admin、user。 */
        public volatile String role = "";
        /** 是否为访客（未登录或游客账号）。 */
        public volatile boolean guest;
        /**
         * 累计请求次数。AtomicLong 的 incrementAndGet 是原子操作，
         * 多个请求线程同时自增也不会丢计数。
         */
        public final AtomicLong requests = new AtomicLong();
        /** 累计接收字节数（客户端上传）。 */
        public final AtomicLong bytesIn = new AtomicLong();
        /** 累计发送字节数（服务器下载）。 */
        public final AtomicLong bytesOut = new AtomicLong();
        /** 上次查询 MAC 的时间，避免短时间内重复执行 arp 命令。 */
        volatile long lastMacLookup;
        /** 上次查询主机名的时间。 */
        volatile long lastHostnameLookup;
        /** 是否已经尝试过主机名解析；用于决定首次是否立即查询。 */
        volatile boolean hostnameTried;

        /**
         * 创建设备档案。构造器是包级私有，只允许本类内部创建，
         * 外部通过 {@code touch(...)} 获取设备。
         *
         * @param ip 已规范化的 IP
         */
        Device(String ip) {
            this.ip = ip;
            // 当前时间同时作为首次访问和最后访问时间。
            this.firstSeen = System.currentTimeMillis();
            this.lastSeen = this.firstSeen;
        }

        /**
         * 判断设备当前是否在线。
         *
         * @return 最后访问时间距离现在不超过 60 秒则返回 true
         */
        public boolean online() {
            // 当前时间减去最后访问时间，得到“多少毫秒没访问了”。
            return System.currentTimeMillis() - lastSeen <= ONLINE_WINDOW_MS;
        }

        /**
         * 返回用于界面展示的名称：优先主机名，其次 User-Agent 推断名。
         *
         * @return 设备显示名，保证非空
         */
        public String displayName() {
            // 主机名非空且不是纯空白时优先使用。
            if (hostname != null && !hostname.isBlank()) {
                return hostname;
            }
            // 否则使用 UA 推断名；连它也为空时再兜底为“未知设备”。
            return uaName == null || uaName.isBlank() ? "未知设备" : uaName;
        }

        /**
         * 返回状态的中文标签。
         *
         * @return “在线”“已暂停”或“已禁用”
         */
        public String stateLabel() {
            return state.label;
        }

        /**
         * 生成用于 JSON 序列化的设备快照。
         *
         * <p>返回 LinkedHashMap 而不是 Device 对象，是因为手写的 Json 工具只认识
         * Map/List 等基础类型；同时可以只暴露需要给前端看的字段。</p>
         *
         * @return 字段名到值的 Map，顺序固定
         */
        public Map<String, Object> snapshot() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ip", ip);
            m.put("name", displayName());
            m.put("ua_name", uaName);
            m.put("hostname", hostname);
            m.put("mac", mac);
            // state.name() 返回枚举常量名（ACTIVE 等），state.label 返回中文。
            m.put("state", state.name());
            m.put("state_label", state.label);
            m.put("online", online());
            m.put("username", username);
            m.put("role", role);
            m.put("guest", guest);
            // AtomicLong.get() 读取当前值；自动装箱成 Long 放入 Map。
            m.put("requests", requests.get());
            m.put("bytes_in", bytesIn.get());
            m.put("bytes_out", bytesOut.get());
            // 前端习惯用“秒”作为时间戳，所以把毫秒除以 1000.0 得到带小数的秒；
            // 使用 1000.0 而不是 1000，是为了避免整数除法丢掉毫秒部分。
            m.put("first_seen", firstSeen / 1000.0);
            m.put("last_seen", lastSeen / 1000.0);
            m.put("user_agent", userAgent);
            return m;
        }
    }

    /**
     * MAC 缓存条目：记录查询结果和查询时间。
     *
     * <p>字段不是 final，因为缓存内容在创建后不再修改，但保持简单即可；
     * 该对象只在 macCache 内部使用，通过整体替换实现更新。</p>
     */
    private static final class MacCache {
        /** 缓存的 MAC；查不到时存字符串“未知”。 */
        String mac;
        /** 查询时刻的毫秒时间戳，用于判断是否过期。 */
        long at;

        /**
         * @param mac 查询结果或“未知”
         * @param at  查询时间（毫秒）
         */
        MacCache(String mac, long at) {
            this.mac = mac;
            this.at = at;
        }
    }

    // ------------------------------------------------------------------
    // 设备记录
    // ------------------------------------------------------------------

    /**
     * 记录一次设备访问（“触碰”设备档案）。
     *
     * <p>如果该 IP 第一次出现，会自动创建档案；随后更新最后访问时间、
     * 请求计数和 User-Agent，并在需要时异步解析 MAC/主机名。</p>
     *
     * @param rawIp     原始 IP，可能带 IPv6 前缀或 zone id
     * @param userAgent 请求头中的 User-Agent，可能为 null
     * @return 对应的设备档案（一定非 null）
     */
    public Device touch(String rawIp, String userAgent) {
        // 统一 IP 形式，避免同一个设备因写法不同被当成两个设备。
        String ip = normalizeIp(rawIp);
        // computeIfAbsent：键不存在时才调用映射函数创建 Device，并原子地放入 Map。
        // Device::new 是构造器引用，等价于 key -> new Device(key)。
        // 多个线程同时访问同一新 IP 时，也只会有一个 Device 被放入。
        Device d = devices.computeIfAbsent(ip, Device::new);
        d.lastSeen = System.currentTimeMillis();
        // 原子自增，返回自增后的值（这里不需要返回值）。
        d.requests.incrementAndGet();
        // 只有提供了非空 UA 才更新，避免后续请求缺少 UA 时把已有信息清空。
        if (userAgent != null && !userAgent.isBlank()) {
            d.userAgent = userAgent;
            d.uaName = deviceLabel(userAgent);
        }
        // 检查是否需要发起 MAC/主机名解析（内部有时间间隔限制）。
        maybeResolve(d);
        return d;
    }

    /**
     * 按 IP 查找设备。
     *
     * @param rawIp 原始 IP
     * @return 设备档案；不存在时返回 null
     */
    public Device get(String rawIp) {
        return devices.get(normalizeIp(rawIp));
    }

    /**
     * 累加设备的收发字节数。
     *
     * @param rawIp 原始 IP
     * @param in    本次接收的字节数（小于等于 0 时忽略）
     * @param out   本次发送的字节数（小于等于 0 时忽略）
     */
    public void recordBytes(String rawIp, long in, long out) {
        Device d = get(rawIp);
        if (d == null) {
            // 设备尚未注册（例如静态资源请求未经过 touch），直接忽略。
            return;
        }
        if (in > 0) {
            d.bytesIn.addAndGet(in);
        }
        if (out > 0) {
            d.bytesOut.addAndGet(out);
        }
    }

    /**
     * 把登录用户绑定到设备上。
     *
     * @param rawIp    原始 IP
     * @param username 用户名，null 会被转成空字符串
     * @param role     角色，null 会被转成空字符串
     * @param guest    是否为访客
     */
    public void attachUser(String rawIp, String username, String role, boolean guest) {
        Device d = get(rawIp);
        // 设了登录信息才更新；设备不存在时静默忽略。
        if (d != null) {
            d.username = username == null ? "" : username;
            d.role = role == null ? "" : role;
            d.guest = guest;
        }
    }

    /**
     * 清除设备上的登录信息。
     *
     * <p>只有当传入用户名为 null，或与设备当前用户名一致时才清除，
     * 避免一个用户的退出操作误清掉同一 IP 上另一个用户的登录状态。</p>
     *
     * @param rawIp    原始 IP
     * @param username 要清除的用户名；null 表示无条件清除
     */
    public void clearUser(String rawIp, String username) {
        Device d = get(rawIp);
        if (d != null && (username == null || username.equals(d.username))) {
            d.username = "";
            d.role = "";
            d.guest = false;
        }
    }

    /**
     * 设置设备状态（正常 / 暂停 / 禁用）。
     *
     * @param rawIp 原始 IP
     * @param state 新状态
     * @return true 表示设备存在且已更新；false 表示设备未注册
     */
    public boolean setState(String rawIp, State state) {
        Device d = get(rawIp);
        if (d == null) {
            return false;
        }
        // volatile 写，其他线程马上能看到新状态。
        d.state = state;
        return true;
    }

    /**
     * 查询设备状态；未注册的设备视为正常。
     *
     * @param rawIp 原始 IP
     * @return 设备状态，默认 ACTIVE
     */
    public State stateOf(String rawIp) {
        Device d = get(rawIp);
        // 三元运算符：设备不存在时返回 ACTIVE，否则返回其状态。
        return d == null ? State.ACTIVE : d.state;
    }

    /**
     * 返回按“管理优先级”排序的设备列表副本。
     *
     * <p>排序规则：已禁用 → 已暂停 → 在线 → 离线；同一组内最后访问时间越新越靠前。</p>
     *
     * @return 新的 List，修改它不会影响内部设备表
     */
    public List<Device> snapshot() {
        // ConcurrentHashMap.values() 是弱一致视图；复制到 ArrayList 后得到一个稳定快照。
        List<Device> list = new ArrayList<>(devices.values());
        // List.sort 接收 Comparator。这里先用 comparingInt 定义第一排序键，
        // 再用 thenComparingLong 追加第二排序键。
        list.sort(Comparator
                // 第一排序键：switch 表达式根据状态返回 0～3 的优先级数字。
                // 枚举的 switch 必须覆盖所有常量，否则编译报错（穷尽性检查）。
                .comparingInt((Device d) -> switch (d.state) {
                    case DISABLED -> 0; // 禁用最优先展示
                    case PAUSED -> 1;   // 其次暂停
                    case ACTIVE -> d.online() ? 2 : 3; // 正常设备中在线优先
                })
                // 第二排序键：用负的 lastSeen 实现“时间越大越靠前”。
                // thenComparingLong 在优先级相同时才比较这个值。
                .thenComparingLong(d -> -d.lastSeen));
        return list;
    }

    /**
     * 统计当前在线设备数量。
     *
     * @return 在线设备数
     */
    public int countOnline() {
        int n = 0;
        // 增强 for 遍历所有设备档案；values() 只返回值，不需要键。
        for (Device d : devices.values()) {
            if (d.online()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 返回设备总数。
     *
     * @return 已注册设备数量
     */
    public int size() {
        return devices.size();
    }

    /** 移除离线且状态正常的设备；暂停/禁用的记录保留，便于管理员查看。 */
    public int removeOffline() {
        int removed = 0;
        // 遍历键值对，因为删除时需要用到键。
        // ConcurrentHashMap 的迭代是“弱一致”的：遍历过程中其他线程的修改
        // 不一定会反映出来，但不会抛出 ConcurrentModificationException。
        for (Map.Entry<String, Device> e : devices.entrySet()) {
            Device d = e.getValue();
            if (!d.online() && d.state == State.ACTIVE) {
                // remove(key, value) 是原子操作：只有当前映射仍然指向 d 时才删除，
                // 防止在判断之后、删除之前设备被其他线程重新激活或替换。
                devices.remove(e.getKey(), d);
                removed++;
            }
        }
        return removed;
    }

    /** 清空所有设备记录（MAC 缓存保留）。 */
    public void clear() {
        devices.clear();
    }

    /**
     * 关闭设备注册表，停止后台解析线程。
     *
     * <p>{@code @Override} 表示重写接口 AutoCloseable 的 close 方法；
     * 在 try-with-resources 结束时会自动调用。</p>
     */
    @Override
    public void close() {
        // shutdownNow 会停止接受新任务，并尝试中断正在执行的任务。
        resolver.shutdownNow();
    }

    // ------------------------------------------------------------------
    // MAC / 主机名解析
    // ------------------------------------------------------------------

    /**
     * 按需触发 MAC / 主机名的异步解析。
     *
     * <p>MAC 每 60 秒最多查询一次；主机名首次立即查询，失败后每 5 分钟重试。
     * 真正耗时的查询被提交到线程池，不会阻塞调用它的 HTTP 请求线程。</p>
     *
     * @param d 需要解析的设备
     */
    private void maybeResolve(Device d) {
        long now = System.currentTimeMillis();
        // 本机回环地址不需要查 ARP/DNS，直接写死。
        if (isLoopback(d.ip)) {
            d.mac = "本机";
            d.hostname = "本机";
            return;
        }
        // 以 Device 对象作为锁：同一个设备同一时刻只有一个线程能进入这段代码，
        // 避免并发请求同时发起重复的查询。不同设备使用不同的锁，互不阻塞。
        synchronized (d) {
            // 距离上次 MAC 查询超过 60 秒才允许再次查询。
            if (now - d.lastMacLookup >= MAC_TTL_MS) {
                // 先更新时间戳，再提交任务；即使任务稍后才执行，也不会重复提交。
                d.lastMacLookup = now;
                // submit 把 lambda 交给线程池异步执行，方法立即返回。
                // lambda 捕获了 d，任务运行时读取 d.ip。
                resolver.submit(() -> {
                    String mac = lookupMac(d.ip);
                    if (mac != null) {
                        d.mac = mac;
                    } else if ("解析中".equals(d.mac)) {
                        // 只有仍停留在“解析中”时才改成“未知”，
                        // 避免覆盖其他线程刚写入的有效 MAC。
                        d.mac = "未知";
                    }
                });
            }
            // 首次尝试，或距离上次查询超过 5 分钟时，重新解析主机名。
            if (!d.hostnameTried || now - d.lastHostnameLookup >= HOSTNAME_RETRY_MS) {
                d.lastHostnameLookup = now;
                d.hostnameTried = true;
                resolver.submit(() -> {
                    String host = lookupHostname(d.ip);
                    // 只有查到非空白结果才覆盖，查询失败时保留原值（通常为空）。
                    if (host != null && !host.isBlank()) {
                        d.hostname = host;
                    }
                });
            }
        }
    }

    /** 查询 ARP 表（带 60 秒缓存）。找不到返回 null。 */
    public String lookupMac(String rawIp) {
        String ip = normalizeIp(rawIp);
        // 回环地址没有 MAC 概念，直接返回中文标记。
        if (isLoopback(ip)) {
            return "本机";
        }
        MacCache cached = macCache.get(ip);
        long now = System.currentTimeMillis();
        // 缓存存在且未过期（小于 60 秒）时直接使用缓存。
        if (cached != null && now - cached.at < MAC_TTL_MS) {
            // 缓存里存“未知”表示上次没查到，对调用方仍返回 null。
            return "未知".equals(cached.mac) ? null : cached.mac;
        }
        // 缓存缺失或过期：真正执行系统命令/读取文件。
        String mac = queryArp(ip);
        // 把结果写入缓存；查不到时存“未知”，避免短时间内反复执行昂贵查询。
        macCache.put(ip, new MacCache(mac == null ? "未知" : mac, now));
        return mac;
    }

    /**
     * 根据操作系统选择查询 ARP 表的方式。
     *
     * @param ip 目标 IPv4 地址
     * @return 大写、冒号分隔的 MAC；查不到返回 null
     */
    private String queryArp(String ip) {
        // os.name 在 Windows 上是 "Windows 10"/"Windows 11" 等，在 Linux 上是 "Linux"。
        // toLowerCase(Locale.ROOT) 统一转小写，避免受土耳其语等特殊区域规则影响。
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            // Windows：执行 arp -a <ip>，从输出中解析 MAC。
            return parseArpCommand(new String[]{"arp", "-a", ip}, ip);
        }
        // Linux: 优先读 /proc/net/arp（无需启动进程）
        try {
            Path arp = Path.of("/proc/net/arp");
            // isReadable 先确认文件存在且可读，避免无谓的异常。
            if (Files.isReadable(arp)) {
                // readAllLines 一次读入所有行；该文件通常很小，可以接受。
                // 第二个参数指定用 UTF-8 解码（文件内容其实都是 ASCII）。
                for (String line : Files.readAllLines(arp, StandardCharsets.UTF_8)) {
                    // trim 去掉首尾空白，再用一个或多个空白字符切分各列。
                    // "\\s+" 是正则：\s 表示空白，+ 表示一个或多个。
                    String[] parts = line.trim().split("\\s+");
                    // /proc/net/arp 的列：IP address、HW type、Flags、HW address、Mask、Device。
                    // parts[0] 是 IP，parts[3] 是 MAC，至少要有 4 列才安全。
                    if (parts.length >= 4 && parts[0].equals(ip)) {
                        Matcher m = MAC_PATTERN.matcher(parts[3]);
                        // matches() 要求整个字符串都符合正则（适合单个 MAC 字段）。
                        if (m.matches()) {
                            // group() 取完整匹配；统一转大写并把短横线替换成冒号。
                            return m.group().toUpperCase(Locale.ROOT).replace('-', ':');
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // 继续尝试 arp 命令
            // 例如容器里没有 /proc/net/arp，或读取权限不足，忽略后走命令方式。
        }
        // Linux/其他系统兜底：执行 arp -n <ip>。
        return parseArpCommand(new String[]{"arp", "-n", ip}, ip);
    }

    /**
     * 执行 arp 命令并解析输出中的 MAC 地址。
     *
     * @param command 命令及参数数组（不经过 shell，避免命令注入）
     * @param ip      目标 IP，用于先过滤出包含它的行
     * @return 大写、冒号分隔的 MAC；命令失败或超时返回 null
     */
    private String parseArpCommand(String[] command, String ip) {
        // Process 代表一个外部子进程；先置 null，便于 finally 中判断。
        Process process = null;
        try {
            // ProcessBuilder 用数组形式传命令，参数之间不会经过 shell 解析。
            // redirectErrorStream(true) 把 stderr 合并到 stdout，
            // 这样无论 arp 往哪个流输出，我们都能读到。
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            StringBuilder out = new StringBuilder();
            // try-with-resources：BufferedReader 在代码块结束时自动关闭。
            // InputStreamReader 把子进程的字节流按 ISO-8859-1 解码；
            // arp 输出基本是 ASCII，用单字节编码可以避免中文系统乱码。
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    process.getInputStream(), StandardCharsets.ISO_8859_1))) {
                String line;
                // readLine() 读到换行返回一行文本，读到流末尾返回 null，
                // 因此循环条件就是“line != null”。
                while ((line = reader.readLine()) != null) {
                    out.append(line).append('\n');
                }
            }
            // 等待子进程结束，最多 2 秒；返回 false 表示超时。
            // 注意：必须在读完输出之后再 waitFor，否则输出很多时管道写满，
            // 子进程会阻塞在写操作上，双方互相等待形成死锁。
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                // 超时：强制终止子进程，避免残留。
                process.destroyForcibly();
                return null;
            }
            // "\\R" 是正则中的“任意换行符”（\r\n、\n、\r 都算），
            // 比 split("\n") 更兼容不同平台的输出格式。
            for (String line : out.toString().split("\\R")) {
                // 只检查包含目标 IP 的行，减少误匹配。
                if (!line.contains(ip)) {
                    continue;
                }
                Matcher m = MAC_PATTERN.matcher(line);
                // find() 在行内任意位置查找匹配（arp 行前面还有 IP、类型等文字）。
                if (m.find()) {
                    return m.group().toUpperCase(Locale.ROOT).replace('-', ':');
                }
            }
        } catch (Exception ignored) {
            // ARP 命令不可用时返回 null
            // 例如系统没有 arp 命令、被安全软件拦截、进程启动失败等。
        } finally {
            // 无论成功、失败还是提前 return，finally 都会执行。
            // 如果子进程仍然存活，强制销毁，防止资源泄漏。
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
            }
        }
        return null;
    }

    /**
     * 通过反向 DNS 查询主机名。
     *
     * <p>该操作可能阻塞数秒，因此只应在线程池中调用，不能直接在 HTTP 请求线程里执行。</p>
     *
     * @param ip 目标 IP
     * @return 主机名；查不到或结果等于 IP/localhost 时返回 null
     */
    private String lookupHostname(String ip) {
        try {
            // getByName 传入 IP 字符串时不会做正向 DNS，只构造 InetAddress。
            InetAddress addr = InetAddress.getByName(ip);
            // getCanonicalHostName 会尝试反向 DNS，得到“规范主机名”；
            // 查不到时它通常直接返回 IP 字符串。
            String host = addr.getCanonicalHostName();
            if (host == null || host.isBlank() || host.equals(ip)) {
                // 规范名不可用时，退回 getHostName（可能触发另一轮查询）。
                host = addr.getHostName();
            }
            // 过滤掉空值、IP 本身和 localhost，这些都不适合作为设备显示名。
            if (host != null && !host.isBlank() && !host.equals(ip)
                    && !host.equalsIgnoreCase("localhost")) {
                return host;
            }
        } catch (Exception ignored) {
            // 无 DNS 时保持空
            // 网络不可达、DNS 超时等都属于正常情况，返回 null 让界面使用 UA 名称。
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /**
     * 规范化 IP 字符串，把同一地址的不同写法统一。
     *
     * <p>处理内容：null/空白 → "unknown"；IPv6 回环 → 127.0.0.1；
     * IPv4-mapped IPv6（如 ::ffff:192.168.1.2）→ 去掉前缀；
     * 带 zone id 的地址（如 fe80::1%eth0）→ 去掉 % 及其后内容。</p>
     *
     * @param ip 原始 IP，可能为 null
     * @return 规范化后的字符串，保证非 null
     */
    public static String normalizeIp(String ip) {
        if (ip == null || ip.isBlank()) {
            return "unknown";
        }
        // 去掉首尾空白，避免 " 192.168.1.2 " 这样的输入。
        String s = ip.trim();
        // IPv6 的回环地址有两种常见写法，都映射到 IPv4 的 127.0.0.1。
        if (s.equals("::1") || s.equals("0:0:0:0:0:0:0:1")) {
            return "127.0.0.1";
        }
        // IPv4-mapped IPv6 地址以 "::ffff:" 开头，长度正好是 7 个字符，
        // substring(7) 取出后面的 IPv4 部分。
        if (s.startsWith("::ffff:")) {
            return s.substring(7);
        }
        // 链路本地 IPv6 可能带 zone id，例如 fe80::1%eth0；
        // indexOf 返回 '%' 的下标，-1 表示不存在。
        int zone = s.indexOf('%');
        if (zone > 0) {
            // 只保留 '%' 之前的部分。
            s = s.substring(0, zone);
        }
        return s;
    }

    /**
     * 判断是否为回环地址。
     *
     * @param ip IP 字符串
     * @return 127.0.0.1 或 localhost 返回 true
     */
    public static boolean isLoopback(String ip) {
        // 常量写在前面可以避免 ip 为 null 时调用 equals 触发空指针。
        return "127.0.0.1".equals(ip) || "localhost".equalsIgnoreCase(ip);
    }

    /**
     * 根据 User-Agent 推断设备类型与浏览器，作为设备名的兜底。
     *
     * <p>判断顺序很重要：Android 的 UA 里也含有 "Linux"，Chrome 的 UA 里也含有
     * "Safari"，所以必须先判断更具体的关键字。</p>
     *
     * @param ua 原始 User-Agent，可能为 null
     * @return 形如“Android 设备 | Chrome”的描述；无法识别时返回“其他设备”
     */
    public static String deviceLabel(String ua) {
        if (ua == null || ua.isBlank()) {
            return "未知设备";
        }
        // 统一转小写后再做 contains 判断，避免大小写差异导致漏判。
        String s = ua.toLowerCase(Locale.ROOT);
        String os = "";
        // 先判断 Android，再判断 Linux（Android UA 里也含 Linux）
        if (s.contains("android")) {
            os = "Android 设备";
        } else if (s.contains("iphone")) {
            os = "iPhone";
        } else if (s.contains("ipad")) {
            os = "iPad";
        } else if (s.contains("harmonyos")) {
            os = "HarmonyOS 设备";
        } else if (s.contains("windows")) {
            os = "Windows 电脑";
        } else if (s.contains("macintosh") || s.contains("mac os x")) {
            os = "Mac";
        } else if (s.contains("linux")) {
            os = "Linux 设备";
        }

        String browser = "";
        // 微信内置浏览器同时包含 Chrome/Safari 标识，因此放在最前面判断。
        if (s.contains("micromessenger")) {
            browser = "微信浏览器";
        } else if (s.contains("edg/")) {
            // Edge 的 UA 也包含 Chrome，必须先判断 Edg/。
            browser = "Edge";
        } else if (s.contains("chrome/") || s.contains("crios/")) {
            browser = "Chrome";
        } else if (s.contains("firefox/") || s.contains("fxios/")) {
            browser = "Firefox";
        } else if (s.contains("safari/") && !s.contains("chrome/")) {
            // Safari 的 UA 含 Safari，但 Chrome 也含 Safari，所以排除 Chrome。
            browser = "Safari";
        } else if (s.contains("curl/")) {
            browser = "curl";
        } else if (s.contains("okhttp")) {
            browser = "OkHttp";
        } else if (s.contains("python")) {
            browser = "Python 客户端";
        } else if (s.contains("java")) {
            browser = "Java 客户端";
        }

        // 系统和浏览器都识别出来时，用“ | ”拼接成更完整的信息。
        if (!os.isEmpty() && !browser.isEmpty()) {
            return os + " | " + browser;
        }
        // 只识别出其中一个时，返回已知的那一个。
        if (!os.isEmpty()) {
            return os;
        }
        if (!browser.isEmpty()) {
            return browser;
        }
        // 完全不认识时的兜底名称。
        return "其他设备";
    }

    // ------------------------------------------------------------------
    // 常用格式化
    // ------------------------------------------------------------------

    /**
     * 把字节数格式化成人类可读的大小（B、KB、MB、GB、TB、PB）。
     *
     * @param n 字节数；负数表示无效
     * @return 例如 "1.5 MB"；n 小于 0 时返回 "-"
     */
    public static String formatSize(long n) {
        if (n < 0) {
            // 负数通常来自未知大小（例如无法读取文件长度），统一显示短横线。
            return "-";
        }
        if (n < 1024) {
            // 不足 1 KB 时直接显示字节，不加小数。
            return n + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB", "PB"};
        double value = n;
        // i 从 -1 开始，因为第一次循环会先除以 1024 再自增到 0（对应 KB）。
        int i = -1;
        // do-while 先执行循环体再判断条件，保证至少除一次。
        // 终止条件：数值已经小于 1024，或已经到达最大单位 PB。
        do {
            value /= 1024;
            i++;
        } while (value >= 1024 && i < units.length - 1);
        // 大于等于 100 时只保留整数（如 "128 MB"），否则保留一位小数（如 "1.5 MB"）。
        // Locale.ROOT 保证小数点始终是“.”，不会因系统区域变成逗号。
        return String.format(Locale.ROOT, value >= 100 ? "%.0f %s" : "%.1f %s",
                value, units[i]);
    }

    /**
     * 把“字节/秒”格式化成带 /s 的速率文本。
     *
     * @param bytesPerSecond 每秒字节数
     * @return 例如 "2.3 MB/s"
     */
    public static String formatRate(double bytesPerSecond) {
        // 先取非负值，再强制转成 long（小数部分直接截断），最后复用 formatSize。
        return formatSize((long) Math.max(0, bytesPerSecond)) + "/s";
    }
}
