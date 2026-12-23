/*
 * 文件：Json.java（手写 JSON 解析与序列化）
 * =========================================
 *
 * <p>作用：提供一个“零依赖”的极简 JSON 工具，负责两件事：</p>
 * <ol>
 *   <li>序列化：把 Java 的 Map、List、数组、字符串、数字、布尔值、null 转成 JSON 文本；</li>
 *   <li>反序列化：用“递归下降”算法把 JSON 文本解析成 Java 对象
 *       （对象→LinkedHashMap，数组→ArrayList，数字→Long/Double，等等）。</li>
 * </ol>
 *
 * <p>项目中的位置：位于项目根目录（默认包）。服务器与浏览器之间的接口数据、
 * 账户文件、设备快照等都通过本类读写，是 Server、Auth、Devices 的共同基础工具。</p>
 *
 * <p>主要类与方法概览：</p>
 * <ul>
 *   <li>{@code stringify(...)} / {@code writeValue(...)}：序列化入口与递归实现；</li>
 *   <li>{@code parse(...)} / {@code parseObject(...)}：解析入口与“失败返回空 Map”的包装；</li>
 *   <li>{@code obj(...)}：用可变参数快速构造有序 Map；</li>
 *   <li>{@code getString/getLong/getDouble/getBoolean/getList/getObject}：带默认值的取值工具；</li>
 *   <li>{@link Parser}：私有静态内部类，真正逐字符扫描 JSON 的解析器。</li>
 * </ul>
 *
 * <p>与其他文件的关系：{@code Server} 用它解析请求体、生成响应；{@code Auth}
 * 用它读写账户 JSON；{@code Devices.Device.snapshot()} 生成的 Map 也由它序列化。</p>
 */

// ArrayList 是动态数组，JSON 数组解析后用它保存元素。
import java.util.ArrayList;
// LinkedHashMap 是“保持插入顺序”的 Map，用来表示 JSON 对象并保持字段顺序。
import java.util.LinkedHashMap;
// List 是有序集合接口。
import java.util.List;
// Map 是键值对集合接口，表示 JSON 对象。
import java.util.Map;

/**
 * 极简 JSON 工具（不依赖任何第三方库）。
 * ====================================
 * 服务器与浏览器之间通过 JSON 交换数据。为了保持项目“下载即可编译”，
 * 这里手写了一个只覆盖本项目所需功能的小型 JSON 解析器/序列化器：
 *   - 支持对象、数组、字符串、数字、布尔值、null
 *   - 字符串支持 \" \\ \/ \b \f \n \r \t 和 \\uXXXX 转义
 *   - 解析失败返回 null，而不是抛出异常
 *
 * 教学提示：真实的大型项目通常直接使用 Jackson / Gson 等库；
 * 本项目之所以手写，是为了让你能看懂“JSON 到底是怎么被读出来的”。
 *
 * <p>本类所有方法都是静态方法，且不保存任何可变状态，因此天然线程安全；
 * 唯一的可变状态是每次 {@code parse} 时新建的 {@link Parser} 对象，各线程互不影响。</p>
 */
public final class Json {

    /**
     * 私有构造器：本类只提供静态方法，不允许创建实例。
     *
     * <p>把构造器设为 private 是 Java 中实现“工具类”的常见做法，
     * 可以防止外部代码误写 {@code new Json()}。</p>
     */
    private Json() {
    }

    // ------------------------------------------------------------------
    // 序列化
    // ------------------------------------------------------------------

    /**
     * 把任意 Java 值序列化成 JSON 字符串。
     *
     * <p>支持的类型：null、String、Boolean、Number、Map、Iterable（如 List）、
     * Object[]；其他类型会调用 {@code String.valueOf} 转成字符串再输出。</p>
     *
     * @param value 待序列化的值，可以为 null
     * @return JSON 文本
     */
    public static String stringify(Object value) {
        // StringBuilder 是可变的字符缓冲区，比反复拼接 String 更高效。
        // 参数 256 是初始容量，只是一个预估，不够时会自动扩容。
        StringBuilder sb = new StringBuilder(256);
        // 递归写入值；真正的类型判断在 writeValue 中完成。
        writeValue(sb, value);
        return sb.toString();
    }

    /**
     * 递归地把一个值写入 StringBuilder。
     *
     * <p>这是序列化的核心：根据运行时类型选择不同的写法。对象/数组会继续调用
     * 自身处理子元素，因此形成递归。递归的终止条件是遇到标量值
     * （null、字符串、布尔、数字）。</p>
     *
     * @param sb    输出缓冲区
     * @param value 待写入的值
     */
    private static void writeValue(StringBuilder sb, Object value) {
        if (value == null) {
            // JSON 的 null 字面量。
            sb.append("null");
        } else if (value instanceof String s) {
            // instanceof 模式匹配（Java 16 起）：判断类型的同时声明变量 s，
            // 后续可以直接使用 s，省去强制类型转换。
            writeString(sb, s);
        } else if (value instanceof Boolean b) {
            // Boolean 自动拆箱后参与三元运算，输出 true 或 false。
            sb.append(b ? "true" : "false");
        } else if (value instanceof Number n) {
            // 所有数字包装类（Integer、Long、Double、BigDecimal…）都继承 Number。
            // JSON 标准不支持 NaN 和 Infinity，遇到时输出 null 以保证结果合法。
            if (n instanceof Double d && (d.isNaN() || d.isInfinite())) {
                sb.append("null");
            } else {
                // 直接 append 会调用数字的 toString()，得到合法的 JSON 数字文本。
                sb.append(n);
            }
        } else if (value instanceof Map<?, ?> map) {
            // Map 对应 JSON 对象：{ "key": value, ... }。
            // 问号是通配符，表示“键和值的类型未知”，这里只做只读遍历。
            sb.append('{');
            // first 用来控制逗号：只有“不是第一个元素”时才在元素前加逗号，
            // 这样不会产生多余的尾随逗号。
            boolean first = true;
            // entrySet() 返回所有键值对；每个元素是 Map.Entry。
            // 循环遍历整个 Map，顺序取决于具体实现（LinkedHashMap 会保持插入顺序）。
            for (Map.Entry<?, ?> e : map.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                // JSON 的键必须是字符串，所以统一用 String.valueOf 转换。
                writeString(sb, String.valueOf(e.getKey()));
                sb.append(':');
                // 递归处理值，值可能是另一个对象或数组。
                writeValue(sb, e.getValue());
            }
            sb.append('}');
        } else if (value instanceof Iterable<?> it) {
            // Iterable 是 List、Set、Queue 等的共同接口，对应 JSON 数组。
            sb.append('[');
            boolean first = true;
            // 增强 for 循环：依次取出集合中的每个元素。
            for (Object item : it) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                // 递归处理元素。
                writeValue(sb, item);
            }
            sb.append(']');
        } else if (value instanceof Object[] arr) {
            // Java 数组不是 Iterable，所以要单独判断。
            // 普通 for 循环用下标遍历，方便通过 i > 0 决定是否加逗号。
            sb.append('[');
            for (int i = 0; i < arr.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                writeValue(sb, arr[i]);
            }
            sb.append(']');
        } else {
            // 兜底：无法识别的类型转成字符串，保证总能输出合法 JSON。
            writeString(sb, String.valueOf(value));
        }
    }

    /**
     * 把一个字符串写成 JSON 字符串字面量（自动加双引号并转义特殊字符）。
     *
     * @param sb   输出缓冲区
     * @param text 原始字符串，不能为 null（调用方已保证）
     */
    private static void writeString(StringBuilder sb, String text) {
        // JSON 字符串必须以双引号开始和结束。
        sb.append('"');
        // 逐字符扫描整个字符串；charAt(i) 取的是 UTF-16 编码单元。
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            // 根据字符选择转义方式。箭头 switch 不会“穿透”，每个分支互不影响。
            switch (c) {
                // 双引号在 JSON 中有特殊含义，必须写成反斜杠加双引号。
                // Java 源码中的 "\\\"" 表示实际字符序列：反斜杠 + 双引号。
                case '"' -> sb.append("\\\"");
                // 反斜杠本身也要转义成两个反斜杠。
                case '\\' -> sb.append("\\\\");
                // 以下都是 JSON 规定的单字符转义形式。
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    // 0x20 以下的控制字符（换行、制表符等已单独处理）在 JSON 中
                    // 不能直接出现，必须写成 \\uXXXX 形式。
                    // U+2028/U+2029 是 JavaScript 的行分隔符，直接放进 JS 代码会出问题，
                    // 所以也一并转义，提升兼容性。
                    if (c < 0x20 || c == '\u2028' || c == '\u2029') {
                        // "%04x" 表示 4 位小写十六进制，不足补 0，例如 000a。
                        // (int) c 把 char 提升为整数，作为格式化参数。
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        // 普通字符原样输出（包括中文，JSON 允许直接使用 UTF-8 中文）。
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }

    // ------------------------------------------------------------------
    // 解析
    // ------------------------------------------------------------------

    /**
     * 解析任意 JSON 文本；格式非法时返回 null。
     *
     * <p>本方法把解析器可能抛出的运行时异常统一转换成 null，调用方只需判空，
     * 不必写 try-catch。这也是本项目“解析失败不崩溃”的设计原则。</p>
     *
     * @param text JSON 文本，可以为 null
     * @return 解析结果（Map/List/String/Long/Double/Boolean/null）；失败返回 null
     */
    public static Object parse(String text) {
        // null 输入直接返回 null，避免 Parser 构造后立刻空指针。
        if (text == null) {
            return null;
        }
        try {
            // 每次解析都创建一个新的 Parser，内部保存“当前读到第几个字符”的位置。
            Parser p = new Parser(text);
            // 从第一个非空白字符开始递归读取一个完整的 JSON 值。
            Object value = p.readValue();
            // 读取完成后跳过尾部空白，例如换行、空格。
            p.skipWhitespace();
            // 必须刚好读到文本末尾；如果还有多余字符（如 "{}{}"），视为格式非法。
            // 三元运算符：atEnd() 为真返回 value，否则返回 null。
            return p.atEnd() ? value : null;
        } catch (RuntimeException e) {
            // 解析器内部用 IllegalArgumentException 报告格式错误，
            // 这里统一捕获所有 RuntimeException 并返回 null。
            // 注意：没有捕获 Error（如内存溢出），那些属于程序无法恢复的问题。
            return null;
        }
    }

    /**
     * 解析 JSON 对象；失败时返回空 Map，避免调用方到处判空。
     *
     * @param text JSON 文本
     * @return 键为 String 的有序 Map；输入不是对象或解析失败时返回空 Map
     */
    public static Map<String, Object> parseObject(String text) {
        Object value = parse(text);
        // 只有解析结果确实是 Map 时才转换；否则走最后的空 Map 分支。
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new LinkedHashMap<>();
            // 遍历原始 Map，把键统一转成 String，值保持原样。
            // 这样调用方拿到的就是 Map<String, Object>，使用时不必再强转键类型。
            for (Map.Entry<?, ?> e : map.entrySet()) {
                out.put(String.valueOf(e.getKey()), e.getValue());
            }
            return out;
        }
        // 返回一个可修改的空 Map，而不是 null，调用方可以放心地继续 put。
        return new LinkedHashMap<>();
    }

    /**
     * 便捷地构造有序 JSON 对象：{@code Json.obj("ok", true, "name", "x")}。
     *
     * <p>{@code Object...} 是可变参数（varargs），调用时可以传任意多个参数，
     * 编译器会自动把它们打包成一个 Object[] 数组。参数按“键、值、键、值”成对出现。</p>
     *
     * <p>如果传入奇数个参数，最后一个键没有对应的值，会被循环条件
     * {@code i + 1 < keyValues.length} 自动忽略。</p>
     *
     * @param keyValues 交替出现的键和值
     * @return 保持插入顺序的 Map
     */
    public static Map<String, Object> obj(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        // i 每次增加 2，因为一个键值对占两个位置；
        // i + 1 < length 保证“值”一定存在，避免数组越界。
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            // 键统一转成字符串；值原样放入（可能是 String、Boolean、数字等）。
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    /**
     * 从 Map 中读取字符串；键不存在或值为 null 时返回默认值。
     *
     * @param map      源 Map
     * @param key      键名
     * @param fallback 默认值
     * @return 字符串值或 fallback
     */
    public static String getString(Map<String, Object> map, String key, String fallback) {
        Object v = map.get(key);
        // 值为 null 时用 fallback；否则用 String.valueOf 转成字符串
        // （数字、布尔值也能被转成对应的文本形式）。
        return v == null ? fallback : String.valueOf(v);
    }

    /**
     * 从 Map 中读取 long；支持 Number 类型和“数字字符串”。
     *
     * @param map      源 Map
     * @param key      键名
     * @param fallback 解析失败时的默认值
     * @return 长整数值或 fallback
     */
    public static long getLong(Map<String, Object> map, String key, long fallback) {
        Object v = map.get(key);
        // JSON 解析出的整数是 Long，其他代码也可能放入 Integer/Double 等 Number。
        if (v instanceof Number n) {
            // longValue() 可能截断小数部分，这是调用方需要知晓的行为。
            return n.longValue();
        }
        try {
            // 不是 Number 时尝试按字符串解析；null 直接返回默认值。
            return v == null ? fallback : Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            // 空字符串、字母、超出 long 范围等都会走到这里。
            return fallback;
        }
    }

    /**
     * 从 Map 中读取 double；支持 Number 类型和“数字字符串”。
     *
     * @param map      源 Map
     * @param key      键名
     * @param fallback 解析失败时的默认值
     * @return 浮点值或 fallback
     */
    public static double getDouble(Map<String, Object> map, String key, double fallback) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            // doubleValue() 会把整数提升为浮点数（可能丢失极大整数的精度）。
            return n.doubleValue();
        }
        try {
            return v == null ? fallback : Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            // 无法解析时回退，保证调用方总能拿到一个可用的 double。
            return fallback;
        }
    }

    /**
     * 从 Map 中读取布尔值，兼容 Boolean、字符串 "true"/"1"（忽略大小写）。
     *
     * <p>注意：除上述情况外都返回 false；只有值为 null 时才使用 fallback。
     * 也就是说字符串 "yes" 会被判为 false。</p>
     *
     * @param map      源 Map
     * @param key      键名
     * @param fallback 值为 null 时使用的默认值
     * @return 布尔值
     */
    public static boolean getBoolean(Map<String, Object> map, String key, boolean fallback) {
        Object v = map.get(key);
        if (v instanceof Boolean b) {
            // 已经是布尔类型，直接拆箱返回。
            return b;
        }
        if (v == null) {
            // 键不存在或值为 null：使用调用方给的默认值。
            return fallback;
        }
        String s = String.valueOf(v).trim();
        // equalsIgnoreCase 忽略大小写比较；"1" 用于兼容部分前端只传 0/1 的习惯。
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

    /**
     * 从 Map 中读取 JSON 数组，失败时返回空列表。
     *
     * <p>{@code @SuppressWarnings("unchecked")} 是注解，用来告诉编译器“这里故意做了
     * 未检查的强制类型转换，请不要报警告”。因为 Java 泛型在运行时会被“擦除”，
     * 无法确认 List 中元素的具体类型，只能由程序员保证。</p>
     *
     * @param map 源 Map
     * @param key 键名
     * @return List；值不是 List 时返回一个新的空 ArrayList（可继续修改）
     */
    @SuppressWarnings("unchecked")
    public static List<Object> getList(Map<String, Object> map, String key) {
        Object v = map.get(key);
        // 三元运算符配合 instanceof：是 List 就强转，否则创建空列表。
        return v instanceof List ? (List<Object>) v : new ArrayList<>();
    }

    /**
     * 从 Map 中读取嵌套 JSON 对象，失败时返回空 Map。
     *
     * @param map 源 Map
     * @param key 键名
     * @return 嵌套 Map；值不是 Map 时返回一个新的空 LinkedHashMap
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> getObject(Map<String, Object> map, String key) {
        Object v = map.get(key);
        // 同样需要未检查的强制转换；运行时只检查外层是不是 Map。
        return v instanceof Map ? (Map<String, Object>) v : new LinkedHashMap<>();
    }

    // ------------------------------------------------------------------
    // 解析器实现
    // ------------------------------------------------------------------

    /**
     * JSON 解析器：用“递归下降”算法逐字符扫描文本。
     *
     * <p>核心思想：为 JSON 的每种结构写一个方法，方法内部按语法顺序读取字符；
     * 遇到嵌套对象或数组时递归调用 {@code readValue()}。字段 {@code pos}
     * 相当于“光标”，始终指向下一个待读取的字符。</p>
     *
     * <p>本类是 private static 内部类，只供 Json 使用。每次 parse 都会创建新实例，
     * 不同线程之间不会共享 pos，因此解析过程是线程安全的。</p>
     */
    private static final class Parser {
        /** 待解析的完整 JSON 文本，构造后不再改变。 */
        private final String text;
        /** 当前读取位置（从 0 开始的下标）；每次读字符后递增。 */
        private int pos;

        /**
         * 创建解析器。
         *
         * @param text 待解析文本，调用方保证非 null
         */
        Parser(String text) {
            this.text = text;
        }

        /**
         * 判断是否已经读到文本末尾。
         *
         * @return true 表示 pos 已经到达或超过文本长度
         */
        boolean atEnd() {
            return pos >= text.length();
        }

        /** 跳过空格、制表符、换行、回车等 JSON 允许的空白字符。 */
        void skipWhitespace() {
            // while 循环不断前进，直到遇到非空白字符或文本结束。
            // 终止条件：pos >= text.length()，或当前字符不属于空白集合。
            while (pos < text.length()) {
                char c = text.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    // 遇到非空白字符就停止，不消费它（留给后续读取）。
                    break;
                }
            }
        }

        /**
         * 读取任意一个 JSON 值：对象、数组、字符串、true/false/null 或数字。
         *
         * <p>这是递归下降的“总入口”：根据首字符决定调用哪个子方法。
         * 子方法读取完自己的结构后会把 pos 停在结构之后，供上层继续读取。</p>
         *
         * @return 解析出的 Java 值
         * @throws IllegalArgumentException 文本为空或语法错误时抛出
         */
        Object readValue() {
            // 先跳过前导空白，保证当前字符是值的第一个字符。
            skipWhitespace();
            if (atEnd()) {
                // 只有空白或空字符串，没有可解析的值。
                throw error("空 JSON");
            }
            // 只“查看”首字符，不移动 pos；具体由下面的分支消费。
            char c = text.charAt(pos);
            // switch 表达式（Java 14 起）：每个分支产生一个值，整体作为返回值。
            // 这里根据首字符分派到不同的解析方法。
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                // true/false/null 都是固定字面量，读取并校验后返回对应值。
                // Boolean.TRUE / Boolean.FALSE 是现成的布尔对象常量。
                case 't' -> readLiteral("true", Boolean.TRUE);
                case 'f' -> readLiteral("false", Boolean.FALSE);
                case 'n' -> readLiteral("null", null);
                // 其余情况一律当作数字处理；如果也不是合法数字，readNumber 会报错。
                default -> readNumber();
            };
        }

        /**
         * 读取一个 JSON 对象，例如 {@code {"name":"x","age":3}}。
         *
         * <p>语法：左花括号、若干“字符串键 : 值”对（用逗号分隔）、右花括号。
         * 空对象 {@code {}} 需要单独处理，因为此时还没有键可读。</p>
         *
         * @return 保持键顺序的 LinkedHashMap
         * @throws IllegalArgumentException 缺少冒号、逗号或右花括号时抛出
         */
        private Map<String, Object> readObject() {
            // 消费左花括号“{”；如果不是这个字符会抛异常。
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            skipWhitespace();
            // 先探测下一个字符是否为“}”，是则说明是空对象。
            if (peek() == '}') {
                // 消费“}”并立即返回空 Map。
                pos++;
                return map;
            }
            // 非空对象：循环读取“键:值”，直到遇到“}”。
            // 这里写成 while(true)，真正的退出条件在循环体内的 return。
            while (true) {
                skipWhitespace();
                // 读取键：JSON 要求键必须是带双引号的字符串。
                String key = readString();
                skipWhitespace();
                // 键和值之间必须有冒号。
                expect(':');
                // 递归读取值：值可能是对象、数组、字符串、数字等任意 JSON 值。
                Object value = readValue();
                map.put(key, value);
                skipWhitespace();
                // 读取分隔符：要么是“}”表示对象结束，要么是“,”表示还有下一对。
                char c = next();
                if (c == '}') {
                    return map;
                }
                if (c != ',') {
                    // 既不是“}”也不是“,”，说明语法错误，例如 {"a":1 "b":2}。
                    throw error("对象缺少逗号");
                }
                // 如果是逗号，循环继续读取下一个键值对。
                // 注意：JSON 不允许尾随逗号，{"a":1,} 会在下一轮 readString 时报错。
            }
        }

        /**
         * 读取一个 JSON 数组，例如 {@code [1,"a",true]}。
         *
         * @return ArrayList，元素按出现顺序保存
         * @throws IllegalArgumentException 缺少逗号或右方括号时抛出
         */
        private List<Object> readArray() {
            // 消费左方括号“[”。
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            // 空数组 [] 单独处理：探测到“]”后立即返回空列表。
            if (peek() == ']') {
                pos++;
                return list;
            }
            // 非空数组：循环读取每个元素。
            // 终止条件同样是循环体内的 return（读到“]”）。
            while (true) {
                // readValue 会自动跳过前导空白，并读取一个完整元素。
                list.add(readValue());
                skipWhitespace();
                // 元素之后必须是“]”或“,”。
                char c = next();
                if (c == ']') {
                    return list;
                }
                if (c != ',') {
                    throw error("数组缺少逗号");
                }
                // 逗号之后继续下一轮，读取下一个元素。
            }
        }

        /**
         * 读取一个带双引号的 JSON 字符串，并处理各种转义。
         *
         * <p>处理流程：消费起始双引号 → 逐字符读取 → 遇到普通字符直接追加 →
         * 遇到反斜杠则再读一个字符判断转义类型 → 遇到结束双引号返回。</p>
         *
         * @return 解码后的字符串
         * @throws IllegalArgumentException 字符串未闭合或转义非法时抛出
         */
        private String readString() {
            // 字符串必须以双引号开头。
            expect('"');
            StringBuilder sb = new StringBuilder();
            // 一直读到结束双引号为止；退出条件在循环体内。
            while (true) {
                // 先检查是否越界，避免 charAt 抛出 IndexOutOfBoundsException。
                if (atEnd()) {
                    throw error("字符串未结束");
                }
                // pos++ 是“后自增”：先把当前字符取出来，再让 pos 指向下一个字符。
                char c = text.charAt(pos++);
                if (c == '"') {
                    // 遇到未转义的双引号，字符串结束。
                    return sb.toString();
                }
                if (c != '\\') {
                    // 普通字符（包括中文）直接追加，然后 continue 进入下一轮。
                    sb.append(c);
                    continue;
                }
                // 到这里说明遇到了反斜杠，需要读取它后面的转义字符。
                if (atEnd()) {
                    // 反斜杠是最后一个字符，没有转义内容。
                    throw error("转义未结束");
                }
                char esc = text.charAt(pos++);
                // 根据转义字符还原成真正的字符。
                switch (esc) {
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    // 斜杠可以用 \/ 转义，但还原后仍是普通斜杠。
                    case '/' -> sb.append('/');
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        // \\uXXXX：后面必须恰好跟 4 个十六进制数字。
                        if (pos + 4 > text.length()) {
                            throw error("Unicode 转义不完整");
                        }
                        // substring(start, end) 取 [start, end) 区间，不包含 end。
                        String hex = text.substring(pos, pos + 4);
                        // 跳过这 4 个字符。
                        pos += 4;
                        try {
                            // Integer.parseInt(hex, 16) 按十六进制解析；
                            // (char) 把 0～65535 的整数还原成 UTF-16 编码单元。
                            // 对于 emoji 等增补字符，JSON 通常会写成两个 \\u 转义，
                            // 这里会依次追加两个 char，它们在 String 中自然组成代理对。
                            sb.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException e) {
                            // 4 个字符中有非十六进制字符。
                            throw error("Unicode 转义非法");
                        }
                    }
                    // JSON 只允许上面这些转义，其他组合一律报错。
                    default -> throw error("未知转义");
                }
            }
        }

        /**
         * 读取一个 JSON 数字，并转换成 Long 或 Double。
         *
         * <p>JSON 数字语法：可选负号、整数部分、可选小数部分、可选指数部分。
         * 这里采用“先扫描出完整 token，再交给 Java 解析”的策略，
         * 避免边扫描边计算，逻辑更清晰。</p>
         *
         * @return 没有小数/指数时返回 Long，否则返回 Double
         * @throws IllegalArgumentException 不是合法数字时抛出
         */
        private Object readNumber() {
            // 记录数字起始位置，最后用 substring 截取整段文本。
            int start = pos;
            // 可选的负号。
            if (peek() == '-') {
                pos++;
            }
            // 整数部分：连续读取所有数字字符。
            // 循环终止条件：到达文本末尾，或当前字符不再是 0～9。
            while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                pos++;
            }
            // floating 标记是否出现过小数点或指数，用于决定最终返回 Long 还是 Double。
            boolean floating = false;
            // 可选的小数部分。
            if (pos < text.length() && text.charAt(pos) == '.') {
                floating = true;
                pos++;
                // 小数点后继续读取数字。
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            // 可选的指数部分，例如 1e3、2.5E-4。
            if (pos < text.length() && (text.charAt(pos) == 'e' || text.charAt(pos) == 'E')) {
                floating = true;
                pos++;
                // 指数可以带正负号。
                if (pos < text.length() && (text.charAt(pos) == '+' || text.charAt(pos) == '-')) {
                    pos++;
                }
                // 指数中的数字。
                while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
                    pos++;
                }
            }
            // 截取从 start 到 pos（不含 pos）的完整数字文本。
            String token = text.substring(start, pos);
            // 空字符串或只有一个负号，都说明没有数字。
            if (token.isEmpty() || "-".equals(token)) {
                throw error("数字非法");
            }
            try {
                if (!floating) {
                    // 纯整数用 Long 保存，避免超过 int 范围时溢出。
                    return Long.parseLong(token);
                }
                // 含小数点或指数时用 Double 保存。
                return Double.parseDouble(token);
            } catch (NumberFormatException e) {
                // 例如 "1.2.3"、"1e" 等，Java 解析器会拒绝。
                throw error("数字非法");
            }
        }

        /**
         * 读取并校验一个固定字面量（true / false / null）。
         *
         * @param literal 期望的字面量文本
         * @param value   校验通过后返回的 Java 值
         * @return 传入的 value
         * @throws IllegalArgumentException 文本不以该字面量开头时抛出
         */
        private Object readLiteral(String literal, Object value) {
            // startsWith(literal, pos) 从当前位置开始比较，避免复制子串。
            if (!text.startsWith(literal, pos)) {
                throw error("常量非法");
            }
            // 跳过整个字面量长度，例如 true 跳过 4 个字符。
            pos += literal.length();
            return value;
        }

        /**
         * 查看当前字符但不移动 pos。
         *
         * @return 当前字符
         * @throws IllegalArgumentException 已到文本末尾时抛出
         */
        private char peek() {
            if (atEnd()) {
                throw error("内容提前结束");
            }
            return text.charAt(pos);
        }

        /**
         * 取出当前字符并向后移动一位。
         *
         * @return 被取出的字符
         * @throws IllegalArgumentException 已到文本末尾时抛出
         */
        private char next() {
            // 先借助 peek 做越界检查，再前进。
            char c = peek();
            pos++;
            return c;
        }

        /**
         * 断言下一个非空白字符等于 expected，并消费它。
         *
         * @param expected 期望的字符，例如 '{'、'['、':'、'"'
         * @throws IllegalArgumentException 字符不匹配时抛出
         */
        private void expect(char expected) {
            // 先跳过空白，允许 { "a":1 } 这种带空格的写法。
            skipWhitespace();
            if (next() != expected) {
                throw error("期望字符 " + expected);
            }
        }

        /**
         * 创建一个带位置信息的格式异常。
         *
         * <p>注意方法返回异常对象而不是直接抛出，这样调用处可以统一写成
         * {@code throw error("...")}，既简洁又能保留异常类型。</p>
         *
         * @param message 错误描述
         * @return IllegalArgumentException 实例
         */
        private RuntimeException error(String message) {
            // 在错误信息后附上当前 pos，方便定位 JSON 出错的位置。
            return new IllegalArgumentException(message + "（位置 " + pos + "）");
        }
    }
}
