/* ============================================================
   局域网文件共享 · Java 版 V1.0.0 - 前端逻辑（app.js）
   新增：扫码免密登录、设备暂停全屏提示、访客角色
   保留：登录/改密、目录浏览、图片/视频/音频预览、搜索、下载

   【这个文件是做什么的】
   浏览器里运行的 JavaScript 脚本，负责整个网页的“交互”：
   登录、改密、浏览目录、搜索、预览/下载文件、显示服务计时等。
   可以把它理解成 Java 桌面程序的“事件处理层 + 界面刷新层”。

   【在项目中的位置】
   位于 web/ 目录，由 index.html 底部的 <script> 标签引入。
   页面结构在 index.html，外观在 style.css，本文件只负责行为。
   它通过 HTTP 接口与 Java 服务端通信，接口返回 JSON 数据。

   【与哪些服务端接口交互】
   POST /api/auth/login             账号密码登录
   POST /api/auth/qr-login          扫码 token 换取会话（免密）
   GET  /api/auth/me                查询当前登录用户信息
   POST /api/auth/change-password   修改密码
   POST /api/auth/logout            退出登录
   GET  /api/list?path=...          列出某个目录的内容
   GET  /api/search?q=...           按文件名搜索
   GET  /api/usage                  服务计时（本次上线/累计）
   GET  /api/device/me              查询当前设备是否被管理员暂停
   GET  /files/{rootIdx}/{path}     读取/下载/缩略图（图片、视频等）

   【主要功能模块概览】
   1. 全局状态与 DOM 缓存       2. 通用工具函数（转义、格式化、URL）
   3. 设备暂停提示与轮询         4. 带 token 的 API 封装
   5. 登录/扫码/自动登录/改密    6. 服务计时
   7. 目录浏览与面包屑           8. 文件网格/列表渲染
   9. 文件预览（图片/视频/音频/文本） 10. 搜索、视图切换、启动逻辑

   【JS 语法速查（面向 Java 初学者）】
   · let / const：声明变量。const 类似 final 引用（不能重新指向别的对象，
     但对象内部属性仍可改）；let 是普通可变变量；var 是旧写法，作用域
     容易出错，本文件不使用。
   · 箭头函数 x => x + 1：类似 Java 的 lambda / 匿名内部类。
     单表达式可省略 return；多行要写 { ... } 和 return。
   · 模板字符串 `abc${x}`：反引号字符串，可插值、可换行；
     本文件为兼容旧写法主要使用普通字符串拼接（+）。
   · 解构 const {a, b} = obj / const [x, y] = arr：按名字或位置拆包，
     类似一次性给多个变量赋值；本文件使用“对象简写”{ username }较多。
   · 展开运算符 ...arr / {...obj}：把数组/对象“摊开”合并，类似
     Java 的 addAll 或复制构造；本文件未使用，但读现代 JS 经常会遇到。
   · 可选链 obj?.prop：obj 为 null/undefined 时返回 undefined 而不报错；
     空值合并 a ?? b：仅当 a 为 null/undefined 时才用 b（与 || 不同，
     || 还会把 0、""、false 当成“假”）。本文件未使用这两种写法。
   · async / await：异步函数语法糖。async 函数总是返回 Promise；
     await 等待 Promise 成功并取出结果，失败会抛异常，可被 try/catch 捕获。
   · Promise：表示“将来才有结果”的对象，类似 Java 的 Future/CompletableFuture；
     用 .then(...) 处理成功、.catch(...) 处理失败。
   · fetch(URL, 选项)：浏览器内置 HTTP 客户端，返回 Promise<Response>；
     response.json() 把响应体按 JSON 解析成 JS 对象（也返回 Promise）；
     response.text() 则按纯文本读取。response.ok 表示状态码是否 2xx。
   · DOM：document.getElementById / querySelector / querySelectorAll 查找元素；
     createElement / appendChild / remove 增删节点；
     textContent 改纯文本，innerHTML 改 HTML 片段；
     element.style.xxx 改内联样式；element.dataset.xxx 读写 data-* 属性。
   · 事件：addEventListener("click", 回调) 注册监听；e.target 是实际触发元素；
     e.preventDefault() 阻止默认行为；e.stopPropagation() 阻止事件冒泡。
   · 闭包：函数会“记住”定义时所在作用域的变量；本文件大量回调依赖它
     保存当前文件名、路径等上下文。
   · 回调：把函数作为参数传给另一个函数（如 setTimeout、forEach），
     由对方在合适时机调用，类似 Java 的 Runnable / Consumer。
   · 数组方法：map（映射）、filter（过滤）、find（找第一个）、
     forEach（遍历）、reduce（归约）、sort（排序）、includes/indexOf、
     split/join、slice/splice、push/pop。多数返回新数组，不修改原数组。
   · Object / JSON：Object.keys/values/entries 遍历属性；
     JSON.stringify 对象转字符串，JSON.parse 字符串转对象
     （类似 Java 的 Jackson/Gson 序列化与反序列化）。
   · URLSearchParams：解析/修改 URL 查询参数，get/delete 等，
     类似 Java 的 URI query 参数解析。
   · Blob / File：二进制大对象与用户选择的文件；本文件未直接使用，
     但上传/下载场景常会用到（可用 URL.createObjectURL 生成临时地址）。
   · localStorage / sessionStorage：浏览器键值存储，值都是字符串；
     localStorage 长期保存，sessionStorage 关闭标签页后清空。
     本文件用 localStorage 记住 token 和视图模式。
   · setInterval / setTimeout：定时器；前者重复执行，后者延迟一次；
     对应 clearInterval / clearTimeout 取消。它们不阻塞主线程。
   · try / catch / finally：异常处理，类似 Java；finally 一定执行，
     常用于恢复按钮、关闭加载状态。JS 的异常可以是任意值，但通常用 Error。
   · === / !==：严格相等，不做隐式类型转换（推荐）；== / != 会先转换类型，
     容易踩坑（例如 "0" == 0 为 true），本文件统一使用 ===。
   ============================================================ */

/*
 * 下面这一对括号叫作 IIFE（立即执行函数表达式）：
 *   (function () { ... })();
 * 效果类似 Java 里的 static 代码块——文件加载后马上执行一次。
 * 作用是制造一个“私有作用域”，里面声明的变量/函数默认不会被
 * 其他脚本看到，避免污染全局命名空间（相当于把成员设为 private）。
 * 初学者可以把它看成：这是一个没有名字的 main 方法，加载即运行。
 */
(function () {
  /*
   * "use strict" 是 ES5 的严格模式开关（必须写在函数第一行才生效）。
   * 类似 Java 编译器更严格的检查：例如禁止给未声明的变量赋值、
   * 禁止把 this 指向全局对象等，能更早暴露拼写错误。
   * 它只是一条字符串语句，不会产生任何运行时副作用。
   */
  "use strict";

  // ---------- 状态 ----------
  /*
   * state 是一个普通 JS 对象，用来保存“全局状态”。
   * 类比 Java：可以把它想成一个 Map<String, Object>，或者一个
   * 只提供 public 字段的配置类；通过 state.token 这样的“点语法”
   * 读取/修改字段（点语法等价于 Map 的 get/put，但更简洁）。
   * const 表示“变量名不能再指向另一个对象”（类似 Java 的 final 引用），
   * 但对象内部的属性仍然可以修改——这点和 final 修饰对象引用一致。
   */
  const state = {
    /*
     * localStorage 是浏览器提供的“本地持久化存储”，类似 Java 里写文件
     * 或存配置，但以 key-value 字符串形式保存在浏览器中，关闭页面后仍在。
     * getItem 取不到时返回 null，所以用 || "" 兜底成空字符串。
     * 这里保存登录令牌 token，下次打开页面可以尝试自动登录。
     */
    token: localStorage.getItem("lfs_token") || "",
    currentPath: "",      // 当前所在目录（相对共享根目录的路径，"" 表示根目录）
    stack: [],            // 目录返回栈：类似 Java 的 ArrayDeque，进入子目录时 push，返回时 pop
    /*
     * 视图模式："grid"（网格）或 "list"（列表）。
     * 同样从 localStorage 读取，实现“记住上次选择”的效果。
     */
    view: localStorage.getItem("lfs_view") || "grid",
    rootIdx: 0,           // 共享根目录编号，会拼进 /files/{rootIdx}/... 的 URL
    searchMode: false,    // 是否处于搜索模式（影响返回按钮和列表刷新）
    previewOpen: false,   // 预览弹层是否打开（影响返回键行为）
    mustChange: false,    // 服务端是否要求强制修改初始密码
    guest: false,         // 当前是否为扫码访客（访客不能改密码）
    // 计时器缓存
    _sessionCal: "",
    _totalCal: "",
  };

  // ---------- DOM ----------
  /*
   * DOM（Document Object Model）是浏览器把 HTML 解析成的“对象树”。
   * 可以类比 Java 的对象图：<div id="app"> 对应一个元素对象，
   * 它的子标签就是子对象。JS 通过 DOM API 查找并修改这些对象，
   * 页面就会随之重绘。
   *
   * 下面把页面中所有需要操作的元素一次性查出来缓存到 els 对象里。
   * 好处：不用每次使用时都去文档树里搜索（查找有性能开销），
   * 代码也更集中；类似 Java 中把常用组件声明成成员变量。
   *
   * document.getElementById("xxx")：按 id 查找唯一元素，
   * 找不到时返回 null。id 必须与 index.html 中的 id 完全一致。
   */
  const els = {
    // 认证页
    authPage: document.getElementById("authPage"),
    loginForm: document.getElementById("loginForm"),
    loginUser: document.getElementById("loginUser"),
    loginPass: document.getElementById("loginPass"),
    loginError: document.getElementById("loginError"),
    btnShowRegister: document.getElementById("btnShowRegister"),
    registerTip: document.getElementById("registerTip"),
    usagePanel: document.getElementById("usagePanel"),
    usageSession: document.getElementById("usageSession"),
    usageSessionCal: document.getElementById("usageSessionCal"),
    usageTotal: document.getElementById("usageTotal"),
    usageTotalCal: document.getElementById("usageTotalCal"),
    // 应用
    app: document.getElementById("app"),
    main: document.getElementById("main"),
    loading: document.getElementById("loading"),
    empty: document.getElementById("empty"),
    breadcrumb: document.getElementById("breadcrumb"),
    pathbar: document.getElementById("pathbar"),
    btnBack: document.getElementById("btnBack"),
    btnView: document.getElementById("btnView"),
    btnSearch: document.getElementById("btnSearch"),
    btnSearchClose: document.getElementById("btnSearchClose"),
    searchbar: document.getElementById("searchbar"),
    searchInput: document.getElementById("searchInput"),
    btnUser: document.getElementById("btnUser"),
    barSession: document.getElementById("barSession"),
    barTotal: document.getElementById("barTotal"),
    // 改密弹层
    changePwdMask: document.getElementById("changePwdMask"),
    newPwd1: document.getElementById("newPwd1"),
    newPwd2: document.getElementById("newPwd2"),
    btnChangePwd: document.getElementById("btnChangePwd"),
    changePwdError: document.getElementById("changePwdError"),
    // 账户面板
    userMask: document.getElementById("userMask"),
    userName: document.getElementById("userName"),
    userRole: document.getElementById("userRole"),
    btnOpenChangePwd: document.getElementById("btnOpenChangePwd"),
    btnLogout: document.getElementById("btnLogout"),
    // 预览
    overlay: document.getElementById("overlay"),
    overlayTitle: document.getElementById("overlayTitle"),
    overlayBody: document.getElementById("overlayBody"),
    overlayActions: document.getElementById("overlayActions"),
    btnClosePreview: document.getElementById("btnClosePreview"),
    toast: document.getElementById("toast"),
    // Java 版新增
    pausedMask: document.getElementById("pausedMask"),
    pausedMsg: document.getElementById("pausedMsg"),
    guestTip: document.getElementById("guestTip"),
  };
  /*
   * 说明：els 以“页面区域”分组（认证页、主应用、改密弹层、账户面板、
   * 预览弹层、暂停遮罩）。点语法 els.authPage 等价于
   * els["authPage"]，就是取出对象里的对应元素。
   * 如果 index.html 改了 id，这里就会得到 null，后续访问 .style
   * 会报错，因此修改 HTML id 时必须同步改这里。
   */

  // ---------- 工具 ----------
  /*
   * toast(msg, ms)：在屏幕底部弹出一条短暂提示。
   * 参数：
   *   msg —— 要显示的文字（字符串）
   *   ms  —— 显示多少毫秒，省略或为 0 时默认 2200 毫秒
   * 返回值：无（undefined）
   * 副作用：修改页面上的 toast 元素，并启动一个定时器。
   *
   * setTimeout(回调, 毫秒)：类似 Java 的 Timer/TimerTask，
   * 在指定时间后执行一次回调；返回一个“定时器编号”。
   * clearTimeout(编号)：取消尚未执行的定时器。
   * 这里把编号挂在函数对象 toast._t 上（JS 函数也是对象，
   * 可以有自己的属性），用于连续弹提示时取消上一条的隐藏任务，
   * 避免它提前把新提示隐藏掉。
   */
  function toast(msg, ms) {
    els.toast.textContent = msg;          // textContent 只改文字，不会解析 HTML（可防注入）
    els.toast.style.display = "block";    // display: block 让元素显示出来（之前是 none）
    clearTimeout(toast._t);
    /*
     * 箭头函数 () => { ... } 是 ES6 简写，类似 Java 的 lambda：
     * 这里作为 setTimeout 的回调（callback），到点后由浏览器调用。
     * 箭头函数没有自己的 this，会沿用外层 this，这点与匿名内部类不同。
     */
    toast._t = setTimeout(() => { els.toast.style.display = "none"; }, ms || 2200);
  }
  /*
   * esc(s)：把文本中的 HTML 特殊字符转义，防止 XSS（跨站脚本注入）。
   * 参数 s：任意值，会先被 String() 转成字符串。
   * 返回值：转义后的字符串。
   * 例如文件名若叫 <img onerror=...>，直接拼进 innerHTML 会被当成标签
   * 执行；转义后变成普通文字，只显示、不执行。类似 Java 输出前的
   * HTML 编码处理（如 Spring 的 HtmlUtils.htmlEscape）。
   *
   * 正则 /[&<>"']/g：全局（g）匹配这五个字符。
   * replace(正则, 回调)：每个匹配都调用回调，用返回的实体替换。
   * 回调 c => ({...}[c]) 中，对象字面量用 key 查 value，相当于 Java 的
   * switch 或 Map 查表；“&” -> “&amp;” 等。
   */
  function esc(s) {
    return String(s).replace(/[&<>"']/g, c => ({
      "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;",
    }[c]));
  }
  /*
   * fmtSize(n)：把字节数格式化成易读的 KB/MB/GB/TB。
   * 参数 n：字节数（数字或数字字符串），null/undefined 时返回空串。
   * 返回值：格式化后的字符串，如 "1.5 MB"。
   * 使用 do...while：先除一次再判断，效果类似 Java 的 do-while，
   * 保证至少循环一次（因为大于等于 1024 才会进来）。
   */
  function fmtSize(n) {
    if (n == null) return "";
    n = Number(n);
    if (n < 1024) return n + " B";
    const u = ["KB", "MB", "GB", "TB"];
    let i = -1;
    do { n /= 1024; i++; } while (n >= 1024 && i < u.length - 1);
    /*
     * toFixed(位数)：保留小数并返回字符串。
     * 这里 >=100 时不保留小数（更简洁），否则保留 1 位。
     */
    return n.toFixed(n >= 100 ? 0 : 1) + " " + u[i];
  }
  /*
   * fileUrl(rel, extra)：拼接访问某个文件的 URL。
   * 参数：
   *   rel   —— 文件相对路径，如 "docs/a b.txt"
   *   extra —— 可选附加查询串，如 "thumb=1"（请求缩略图）
   * 返回值：形如 /files/0/docs/a%20b.txt?token=... 的字符串。
   *
   * 副作用：只读取 state.token，不发请求。
   * 关键点：token 放在查询参数里，服务端据此校验身份；
   * encodeURIComponent 会把空格、中文、/ 之外的符号转成 %XX，
   * 避免路径/参数被截断（类似 Java 的 URLEncoder）。
   */
  function fileUrl(rel, extra) {
    /*
     * rel.split("/")：按 / 切成数组，类似 Java 的 String.split。
     * .map(encodeURIComponent)：对数组每个元素做编码，返回新数组
     *   （类似 Java Stream 的 map，不会修改原数组）。
     * .join("/")：再把数组拼回字符串（类似 String.join）。
     * 这样逐段编码可以保留路径分隔符 / 不被打码。
     */
    const base = "/files/" + state.rootIdx + "/" +
      rel.split("/").map(encodeURIComponent).join("/");
    // 拼 query：extra 可能含 ?（如 "thumb=1"），统一处理
    // includes("?") 判断子串是否存在，类似 Java 的 String.contains。
    let url = base;
    if (extra) url += (extra.includes("?") ? "" : "?") + extra;
    // token 永远附在最后：若前面已有 ? 就用 & 连接，否则用 ?。
    url += (url.includes("?") ? "&" : "?") + "token=" + encodeURIComponent(state.token);
    return url;
  }
  /*
   * fileTypeIcon(ext)：根据扩展名返回一个 emoji 图标。
   * 参数 ext：扩展名，如 ".jpg"（可能带大小写）。
   * 返回值：对应的 emoji；不认识的扩展名返回通用文档图标。
   *
   * map 是一个普通对象，充当“查表/字典”。对象字面量的键值对
   * 类似 Java 的 HashMap<String,String>；map[key] 取不到时是
   * undefined，所以最后用 || "📄" 提供默认值。
   * toLowerCase() 统一转小写，避免 ".JPG" 查不到。
   */
  function fileTypeIcon(ext) {
    const map = {
      ".jpg": "🖼️", ".jpeg": "🖼️", ".png": "🖼️", ".gif": "🖼️", ".bmp": "🖼️",
      ".webp": "🖼️", ".svg": "🖼️", ".ico": "🖼️", ".tiff": "🖼️",
      ".mp4": "🎬", ".mkv": "🎬", ".webm": "🎬", ".avi": "🎬", ".mov": "🎬",
      ".ts": "🎬", ".flv": "🎬", ".m4v": "🎬", ".wmv": "🎬",
      ".mp3": "🎵", ".wav": "🎵", ".ogg": "🎵", ".m4a": "🎵", ".aac": "🎵", ".flac": "🎵",
      ".pdf": "📕", ".doc": "📘", ".docx": "📘", ".xls": "📗", ".xlsx": "📗",
      ".ppt": "📙", ".pptx": "📙", ".txt": "📄", ".md": "📄", ".log": "📄",
      ".csv": "📊", ".json": "📄", ".xml": "📄", ".zip": "🗜️", ".rar": "🗜️",
      ".7z": "🗜️", ".exe": "⚙️", ".dll": "⚙️",
    };
    return map[String(ext).toLowerCase()] || "📄";
  }
  /*
   * 可生成缩略图的扩展名白名单（图片类）。
   * 数组类似 Java 的 String[]；indexOf(x) 返回下标或 -1，
   * 所以 “indexOf(ext) >= 0” 等价于 Java 的 List.contains。
   * 用 const 声明表示不再重新赋值（内容理论上仍可改，但代码不会改）。
   */
  const THUMB_EXTS = [".jpg", ".jpeg", ".png", ".bmp", ".webp", ".gif", ".ico", ".tiff", ".tif"];

  // ---------- 设备暂停提示（Java 版新增） ----------
  /*
   * 管理员可在服务端“暂停”某台设备：此时接口会返回 HTTP 423。
   * 前端用全屏遮罩盖住页面，并每隔 2 秒询问一次设备状态，
   * 恢复后自动继续，用户不需要手动刷新。
   *
   * pausedTimer 保存 setInterval 的编号；let 声明表示这个变量
   * 之后可以重新赋值（类似 Java 的普通局部/成员变量）。
   */
  let pausedTimer = null;
  /*
   * showPaused(msg)：显示“设备已被暂停”全屏遮罩。
   * 参数 msg：提示文字，可省略。
   * 返回值：无。副作用：改 DOM、启动轮询定时器。
   * if (!els.pausedMask) 是“空值保护”：如果页面没有这个元素
   * （例如旧版 HTML），直接返回，避免报错。
   */
  function showPaused(msg) {
    if (!els.pausedMask) return;
    els.pausedMsg.textContent = msg || "管理控制台已暂停此设备的访问。";
    els.pausedMask.style.display = "flex";
    /*
     * setInterval(函数, 毫秒)：每隔指定时间重复执行，类似 Java 的
     * ScheduledExecutorService.scheduleAtFixedRate。
     * 若已有定时器（pausedTimer 不为 null）就不重复创建，
     * 避免多个轮询叠加。
     */
    if (!pausedTimer) {
      pausedTimer = setInterval(checkPausedResume, 2000);
    }
  }
  /*
   * hidePaused()：隐藏暂停遮罩并停止轮询。
   * 参数：无；返回值：无。
   * clearInterval 用于取消 setInterval 创建的循环定时器。
   */
  function hidePaused() {
    if (els.pausedMask) els.pausedMask.style.display = "none";
    if (pausedTimer) {
      clearInterval(pausedTimer);
      pausedTimer = null;
    }
  }
  /*
   * checkPausedResume()：向服务端询问当前设备状态。
   * 参数：无；返回值：Promise<void>（异步函数总是返回 Promise）。
   * 副作用：根据状态隐藏遮罩、重新校验会话或刷新页面。
   *
   * async 表示函数内部可以使用 await；await 会“等待”Promise 完成，
   * 写法上像同步代码，但不会阻塞浏览器主线程。
   * fetch 的 cache: "no-store" 表示不要使用浏览器缓存，确保拿到最新状态。
   */
  async function checkPausedResume() {
    try {
      const res = await fetch("/api/device/me", { cache: "no-store" });
      /*
       * res.json() 也是异步的：读取响应体并解析成 JS 对象。
       * 这里省略了 res.ok 判断，因为下面只关心 state 字段。
       */
      const d = await res.json();
      // 分支一：设备已恢复 -> 收起遮罩；若之前有登录态则重新校验会话
      if (d.state === "ACTIVE") {
        hidePaused();
        if (state.token) {
          toast("设备已恢复，正在继续…");
          // 重新走一次会话校验：若管理员在此期间注销了会话，会自然回到登录页
          tryAutoLogin();
        }
      } else if (d.state === "DISABLED") {
        // 被禁用时页面本身也会被服务端拒绝，刷新即可看到提示
        location.reload();
      }
      // 其他状态（例如仍为 PAUSED）不处理，等待下一次轮询。
    } catch (e) {
      // 网络断开时继续轮询
      // catch 捕获 await 期间发生的网络异常；这里故意忽略。
    }
  }

  // ---------- API（统一附带 token） ----------
  /*
   * apiGet(url, noAuth)：封装 GET 请求，统一附带登录 token 并处理错误。
   * 参数：
   *   url    —— 接口地址，可已带查询串
   *   noAuth —— 为 true 时不附加 token（登录、扫码等接口）
   * 返回值：Promise<解析后的 JSON 对象>；失败时抛出 Error。
   * 副作用：可能显示暂停遮罩、清理本地登录态。
   *
   * fetch(地址, 选项) 是浏览器内置的 HTTP 客户端，返回一个 Promise。
   * Promise 表示“将来才会有结果的值”，类似 Java 的 Future；
   * await 等待它成功，失败则跳到 catch 或让异常向外抛出。
   * Response.status 是 HTTP 状态码；Response.ok 表示 200~299。
   */
  async function apiGet(url, noAuth) {
    // 若 URL 已有 ?，追加参数要用 &，否则用 ?（与 Java 拼 URL 同理）。
    const sep = url.includes("?") ? "&" : "?";
    // 三元运算符 条件 ? 值1 : 值2，相当于 Java 的 ?:。
    const full = noAuth ? url : url + sep + "token=" + encodeURIComponent(state.token);
    const res = await fetch(full, { cache: "no-store" });
    /*
     * res.json() 读取响应体并解析 JSON，返回 Promise。
     * 若响应不是合法 JSON，会 reject；这里接一个 .catch 回调，
     * 返回一个兜底对象，保证后续代码拿到的一定是对象。
     * catch(() => ({...})) 中箭头函数返回对象时要用括号包住，
     * 否则 { 会被当成函数体而不是对象字面量。
     */
    const data = await res.json().catch(() => ({ ok: false, error: "响应异常" }));
    // 423 Locked：设备被管理员暂停 -> 弹全屏遮罩并抛出一个带标记的错误。
    if (res.status === 423) {
      showPaused(data.error);
      const err = new Error(data.error || "设备已被管理员暂停");
      err.paused = true;   // JS 对象可随时添加属性，用来自定义错误类型
      throw err;           // 类似 Java 的 throw new RuntimeException(...)
    }
    // 401 Unauthorized：会话过期/令牌无效 -> 清理本地状态，回到登录页。
    if (res.status === 401) {
      doLogoutLocal();
      throw new Error("登录已过期，请重新登录");
    }
    // 其他非 2xx 响应：优先使用服务端返回的 error 文案。
    if (!res.ok) throw new Error(data.error || ("HTTP " + res.status));
    return data;
  }
  /*
   * apiPost(url, body, noAuth)：封装 POST 请求。
   * 参数：
   *   url    —— 接口地址
   *   body   —— 要发送的对象，会被 JSON.stringify 序列化成 JSON 文本
   *   noAuth —— 为 true 时不附加 token
   * 返回值：Promise<解析后的 JSON 对象>；失败时抛出 Error。
   * 副作用：同 apiGet（暂停遮罩、401 时退出登录）。
   *
   * 请求头 Content-Type: application/json 告诉服务端“请求体是 JSON”，
   * 类似 Java 里设置 HttpServletRequest 的 Content-Type。
   */
  async function apiPost(url, body, noAuth) {
    const sep = url.includes("?") ? "&" : "?";
    const full = noAuth ? url : url + sep + "token=" + encodeURIComponent(state.token);
    const res = await fetch(full, {
      method: "POST",                                   // HTTP 方法
      headers: { "Content-Type": "application/json" },  // 声明请求体格式
      /*
       * JSON.stringify 把 JS 对象转成 JSON 字符串；
       * 类似 Java 的 ObjectMapper.writeValueAsString。
       * body 为空时传空对象 {}，避免服务端解析失败。
       */
      body: JSON.stringify(body || {}),
      cache: "no-store",
    });
    // 与 apiGet 相同的错误处理流程：先兜底解析，再按状态码分类。
    const data = await res.json().catch(() => ({ ok: false, error: "响应异常" }));
    if (res.status === 423) {
      showPaused(data.error);
      const err = new Error(data.error || "设备已被管理员暂停");
      err.paused = true;
      throw err;
    }
    if (res.status === 401) {
      doLogoutLocal();
      throw new Error("登录已过期，请重新登录");
    }
    if (!res.ok) throw new Error(data.error || ("HTTP " + res.status));
    return data;
  }

  // ---------- 认证流程 ----------
  /*
   * showAuth()：切换到登录页。
   * 参数/返回值：无。
   * 副作用：把主应用和两个弹层隐藏，再显示认证页。
   * 这里通过内联 style.display 控制显隐，CSS 类无法覆盖内联样式。
   */
  function showAuth() {
    els.app.style.display = "none";
    els.changePwdMask.style.display = "none";
    els.userMask.style.display = "none";
    els.authPage.style.display = "flex";   // flex 让登录卡片保持居中布局
  }
  /*
   * showApp()：切换到主应用界面。
   * 参数/返回值：无。副作用：隐藏登录页、显示主应用。
   */
  function showApp() {
    els.authPage.style.display = "none";
    els.app.style.display = "flex";
  }
  /*
   * doLogoutLocal()：只清理“本地”登录状态，不调用服务端。
   * 参数/返回值：无。
   * 副作用：清空 token、删除 localStorage 中的持久化令牌、
   * 恢复按钮显示、回到登录页。
   * 401 过期时也调用它，保证界面状态与令牌一致。
   */
  function doLogoutLocal() {
    state.token = "";
    state.guest = false;
    localStorage.removeItem("lfs_token");
    // 访客提示与改密按钮要先恢复默认，否则下次登录可能残留错误状态。
    if (els.guestTip) els.guestTip.style.display = "none";
    if (els.btnOpenChangePwd) els.btnOpenChangePwd.style.display = "block";
    showAuth();
  }

  // 扫码免密登录（Java 版新增）
  // 二维码地址形如 http://192.168.0.100:8080/?qr=<token>，
  // 前端取出 token 后交给 /api/auth/qr-login 换取会话，并立即从地址栏抹掉 token。
  /*
   * tryQrLogin()：处理 URL 中的扫码登录参数。
   * 参数：无（从当前地址栏读取）。
   * 返回值：Promise<boolean> —— 地址栏有 qr 参数并已处理返回 true，
   *         没有 qr 参数返回 false（调用方据此决定是否走自动登录）。
   * 副作用：修改地址栏、发请求、保存 token、切换页面、加载目录。
   *
   * 扫码流程：管理端生成 http://ip:port/?qr=一次性令牌，
   * 手机打开后本函数取到 qr，向服务端换取正式会话 token。
   */
  async function tryQrLogin() {
    /*
     * URL 是浏览器内置的地址解析类（类似 Java 的 java.net.URL）。
     * location.href 是当前完整地址。
     * searchParams 是 URLSearchParams 对象，用来读写 ?a=b&c=d 查询参数。
     */
    const url = new URL(location.href);
    const qr = url.searchParams.get("qr");   // 不存在时返回 null
    if (!qr) return false;

    /*
     * 用完立即从地址栏删除 qr，避免令牌留在历史记录/截图里。
     * history.replaceState 修改地址栏但不刷新页面、不新增历史记录；
     * 类似 Java Web 里的 sendRedirect 但发生在浏览器端且不重新请求。
     */
    url.searchParams.delete("qr");
    history.replaceState(null, "", url.pathname + url.search + url.hash);

    try {
      // noAuth = true：扫码接口本身不需要旧 token
      const data = await apiPost("/api/auth/qr-login", { token: qr }, true);
      state.token = data.token;
      state.guest = true;          // 标记为扫码访客
      state.mustChange = false;    // 访客不要求改密
      localStorage.setItem("lfs_token", data.token);
      document.title = "📁 局域网文件共享 · 扫码访客";
      hidePaused();
      showApp();
      loadDir("");
      startUsageLoop();
      toast("扫码登录成功，无需输入密码 ✅", 3000);
    } catch (err) {
      // 令牌失效/过期：回到登录页并显示错误文案
      showAuth();
      els.loginError.textContent = err.message || "二维码已失效，请刷新后重试";
    }
    return true;
  }

  /*
   * tryAutoLogin()：用本地保存的 token 尝试恢复登录状态。
   * 参数：无。
   * 返回值：Promise<void>。
   * 副作用：请求 /api/auth/me、设置标题、进入主界面、可能弹出改密层。
   * 逻辑：没有 token 直接显示登录页；有 token 则让服务端校验。
   */
  async function tryAutoLogin() {
    if (!state.token) { showAuth(); return; }
    try {
      const me = await apiGet("/api/auth/me");
      state.mustChange = me.must_change_password;
      /*
       * 判断访客身份：服务端可能用 role 字段，也可能用布尔 guest 字段，
       * 两种都兼容。|| 是逻辑或，=== 是严格相等（不自动做类型转换，
       * 类似 Java 的 ==，比 JS 的 == 更安全）。
       */
      state.guest = me.role === "guest" || me.guest === true;
      document.title = "📁 局域网文件共享 · " +
        (state.guest ? "扫码访客" : (me.username || ""));
      showApp();
      // 强制改密：打开弹层并标记 forced，禁止直接关闭
      if (me.must_change_password) {
        openChangePwd(true);
      }
      loadDir("");
      startUsageLoop();
    } catch (e) {
      // 设备被暂停时不要跳回登录页：全屏遮罩会盖住页面，恢复后自动继续
      if (e.paused) {
        showApp();
      } else {
        showAuth();
      }
    }
  }

  // 登录
  /*
   * 为登录表单绑定 submit（提交）事件。
   * addEventListener(事件名, 回调)：注册监听器，事件发生时浏览器调用回调。
   * 表单按回车或点“登录”按钮都会触发 submit，比只监听按钮点击更完整。
   * 回调是 async 箭头函数：内部可用 await；e 是事件对象。
   */
  els.loginForm.addEventListener("submit", async (e) => {
    /*
     * 阻止表单的默认提交行为（默认会刷新页面并跳转）。
     * 我们要用 fetch 异步登录，所以必须 preventDefault。
     */
    e.preventDefault();
    const username = els.loginUser.value.trim();  // trim 去掉首尾空格
    const password = els.loginPass.value;
    if (!username || !password) return;           // 空值不提交（!空串 为 true）
    els.loginError.textContent = "";
    const btn = document.getElementById("loginBtn");
    btn.disabled = true; btn.textContent = "登录中…";  // 防重复点击
    try {
      /*
       * 对象简写 { username, password } 等价于
       * { username: username, password: password }。
       */
      const data = await apiPost("/api/auth/login",
        { username, password }, true);
      state.token = data.token;
      state.guest = false;
      localStorage.setItem("lfs_token", data.token);
      state.mustChange = data.user.must_change_password;
      document.title = "📁 局域网文件共享 · " + data.user.username;
      hidePaused();
      showApp();
      if (state.mustChange) openChangePwd(true);
      loadDir("");
      startUsageLoop();
    } catch (err) {
      // 登录失败：把服务端错误显示在表单下方
      els.loginError.textContent = err.message || "登录失败";
    } finally {
      /*
       * finally 无论成功失败都会执行（类似 Java 的 finally），
       * 用来恢复按钮，避免一直停留在“登录中…”。
       */
      btn.disabled = false; btn.textContent = "登 录";
    }
  });

  // 注册选项（仅提示，后续版本开放）
  /*
   * 点击“注册新账户”时切换提示文字的显示/隐藏。
   * 这里依赖一个初始状态：HTML 中 registerTip 带有 style="display:none"，
   * 所以第一次点击会显示。
   */
  els.btnShowRegister.addEventListener("click", () => {
    const tip = els.registerTip;
    tip.style.display = tip.style.display === "none" ? "block" : "none";
  });

  // 密码显示切换（登录）
  /*
   * 点击眼睛图标，在 password（掩码）与 text（明文）之间切换。
   * input.type 是 DOM 属性，修改后立即生效，无需重新渲染页面。
   */
  document.getElementById("toggleLoginPass").addEventListener("click", () => {
    const inp = els.loginPass;
    inp.type = inp.type === "password" ? "text" : "password";
  });

  // 改密弹层
  /*
   * openChangePwd(forced)：打开修改密码弹层。
   * 参数 forced：true 表示“首次登录强制改密”，此时不显示原密码框，
   *              且不允许点背景关闭；false 表示用户主动改密，需要原密码。
   * 返回值：无。
   * 副作用：切换弹层显示、修改说明文字、在 data-* 上记录模式。
   */
  function openChangePwd(forced) {
    els.userMask.style.display = "none";
    els.changePwdMask.style.display = "flex";
    els.changePwdError.textContent = "";
    /*
     * querySelector(CSS选择器) 返回第一个匹配的元素（类似
     * document.querySelector 是 CSS 选择器版 getElementById）。
     * "#changePwdMask .modal-desc" 表示 id 为 changePwdMask 的元素内部、
     * class 为 modal-desc 的后代元素。
     */
    if (forced) {
      document.querySelector("#changePwdMask .modal-desc").textContent =
        "为了安全，管理员初始密码必须修改后才能使用。新密码长度 8~64 位。";
    } else {
      document.querySelector("#changePwdMask .modal-desc").textContent =
        "输入原密码和新密码。新密码长度 8~64 位。";
    }
    /*
     * dataset 用来读写 HTML 的 data-* 自定义属性：
     * els.changePwdMask.dataset.forced = "1" 会变成
     * HTML 上的 data-forced="1"（String 类型）。
     * 记下是否强制：强制时不允许关闭弹层。
     */
    els.changePwdMask.dataset.forced = forced ? "1" : "0";
  }
  /*
   * 为所有带 data-target 属性的“眼睛”按钮绑定密码显隐切换。
   * querySelectorAll 返回所有匹配元素（类数组，可用 forEach 遍历）；
   * 选择器 ".pass-toggle[data-target]" 表示同时有 class 和 data-target。
   * b 是当前按钮；b.dataset.target 就是 data-target 的值（输入框 id）。
   * 这里每个按钮都创建一个闭包（closure）：回调函数记住了自己的 b。
   */
  document.querySelectorAll(".pass-toggle[data-target]").forEach(b => {
    b.addEventListener("click", () => {
      const inp = document.getElementById(b.dataset.target);
      if (inp) inp.type = inp.type === "password" ? "text" : "password";
    });
  });

  // 在改密弹层中动态插入"原密码"输入框（非强制改密时需要）
  /*
   * ensureOldPwdField()：确保弹层中存在“原密码”输入框。
   * 参数/返回值：无。
   * 副作用：若不存在，则创建 DOM 节点并插入到“确认修改”按钮之前。
   * 用“先检查再插入”保证重复调用不会出现多个输入框（幂等）。
   */
  function ensureOldPwdField() {
    if (document.getElementById("oldPwd")) return;
    const wrap = document.createElement("div");
    wrap.className = "field";       // className 对应 HTML 的 class 属性
    wrap.id = "oldPwdField";
    /*
     * innerHTML 用一段 HTML 文本生成子节点；这里是固定字符串，
     * 不含用户输入，所以没有注入风险。
     * 注意：这会替换元素内部原有内容，但 wrap 是新建的空 div。
     */
    wrap.innerHTML =
      '<label for="oldPwd">原密码</label>' +
      '<input type="password" id="oldPwd" placeholder="请输入当前密码" autocomplete="off">';
    const btn = els.btnChangePwd;
    /*
     * parentNode 是父元素；insertBefore(新节点, 参照节点)
     * 把新节点插到参照节点前面（类似 Java List 的 add(index, e)）。
     */
    btn.parentNode.insertBefore(wrap, btn);
  }
  /*
   * removeOldPwdField()：移除动态插入的“原密码”输入框。
   * 参数/返回值：无。元素不存在时安全跳过。
   */
  function removeOldPwdField() {
    const of = document.getElementById("oldPwdField");
    if (of) of.remove();   // Element.remove() 从 DOM 树中删除自身
  }

  // 非强制改密：从账户面板进入，需要原密码（扫码访客不允许改密）
  /*
   * 账户面板里的“修改密码”按钮。
   * 访客没有密码，直接提示并 return（提前结束，类似 Java 的 guard clause）。
   */
  els.btnOpenChangePwd.addEventListener("click", () => {
    if (state.guest) {
      toast("扫码访客无需密码，也不能修改密码");
      return;
    }
    openChangePwd(false);   // false = 非强制，需要原密码
    ensureOldPwdField();
  });

  // 统一的改密提交（唯一监听器）
  /*
   * “确认修改”按钮的点击处理（async 因为要发请求）。
   * 先做本地校验，全部通过后再调用服务端，减少无效请求。
   */
  els.btnChangePwd.addEventListener("click", async () => {
    // dataset 里的值永远是字符串，所以和 "1" 比较。
    const forced = els.changePwdMask.dataset.forced === "1";
    const oldInput = document.getElementById("oldPwd");
    // 强制改密：初始密码就是登录时输入的密码；非强制：需输入原密码
    // 条件运算符嵌套：oldInput 可能为 null，先判空再取 value。
    const oldPwd = forced ? els.loginPass.value : (oldInput ? oldInput.value : "");
    const p1 = els.newPwd1.value, p2 = els.newPwd2.value;
    els.changePwdError.textContent = "";
    // 校验一：非强制模式下必须填原密码
    if (!forced && !oldPwd) {
      els.changePwdError.textContent = "请输入原密码";
      return;
    }
    // 校验二：新密码长度 8~64（!p1 同时排除空串）
    if (!p1 || p1.length < 8 || p1.length > 64) {
      els.changePwdError.textContent = "新密码长度需在 8~64 位之间";
      return;
    }
    // 校验三：两次输入必须一致
    if (p1 !== p2) {
      els.changePwdError.textContent = "两次输入的密码不一致";
      return;
    }
    try {
      // 字段名使用服务端约定的下划线风格（old_password/new_password）
      await apiPost("/api/auth/change-password",
        { old_password: oldPwd, new_password: p1 });
      els.changePwdMask.style.display = "none";
      els.newPwd1.value = ""; els.newPwd2.value = "";
      removeOldPwdField();
      state.mustChange = false;
      toast("密码修改成功 ✅");
      loadDir(state.currentPath || "");   // 刷新当前目录（保持所在位置）
    } catch (err) {
      els.changePwdError.textContent = err.message || "修改失败";
    }
  });

  // 改密弹层背景点击关闭（强制改密时不可关闭）
  /*
   * 点击遮罩空白处关闭弹层。
   * e.target 是“实际被点击的元素”。只有当点击的正是遮罩本身
   * （而不是里面的卡片/输入框）时才算点背景。
   * 强制改密（data-forced="1"）时不允许关闭。
   */
  els.changePwdMask.addEventListener("click", (e) => {
    if (e.target === els.changePwdMask && els.changePwdMask.dataset.forced !== "1") {
      els.changePwdMask.style.display = "none";
      removeOldPwdField();
    }
  });

  // 账户面板
  /*
   * 点击右上角头像：先向服务端查询最新用户信息，再填充并打开面板。
   * 不直接使用登录时缓存的用户名，是为了保证角色/状态是最新的。
   */
  els.btnUser.addEventListener("click", async () => {
    try {
      const me = await apiGet("/api/auth/me");
      const guest = me.role === "guest" || me.guest === true;
      state.guest = guest;
      els.userName.textContent = me.username;
      // 嵌套三元：先判断访客，再判断管理员，最后普通用户。
      els.userRole.textContent = guest
        ? "扫码访客 · 免密登录"
        : (me.role === "admin" ? "管理员 · 最高权限" : "普通用户");
      els.btnOpenChangePwd.style.display = guest ? "none" : "block";
      if (els.guestTip) els.guestTip.style.display = guest ? "block" : "none";
      els.userMask.style.display = "flex";
    } catch (e) {
      toast("获取账户信息失败");
    }
  });
  // 账户面板也支持点背景关闭（点卡片内部不会关闭）。
  els.userMask.addEventListener("click", (e) => {
    if (e.target === els.userMask) els.userMask.style.display = "none";
  });
  /*
   * 退出登录：先通知服务端注销会话，再清理本地状态。
   * 即使服务端请求失败也继续本地退出（离线/网络异常时也要能退出）。
   * 空对象 {} 作为 POST 请求体，表示“没有额外参数”。
   */
  els.btnLogout.addEventListener("click", async () => {
    // 带上会话令牌，服务端才能真正注销会话
    try { await apiPost("/api/auth/logout", {}); } catch (e) { /* 忽略 */ }
    doLogoutLocal();
    toast("已退出登录");
  });

  // ---------- 服务计时（实时） ----------
  /*
   * usageTimer 保存计时轮询的编号；null 表示尚未启动。
   * 只用一个全局定时器，避免每次登录/自动登录都新增一个。
   */
  let usageTimer = null;
  /*
   * startUsageLoop()：启动“服务计时”轮询（每秒一次）。
   * 参数/返回值：无。
   * 副作用：立即请求一次，然后创建 setInterval。
   * 重复调用是安全的：已有定时器就直接返回。
   */
  function startUsageLoop() {
    if (usageTimer) return;
    /*
     * tick 是一个 async 箭头函数（局部变量），作为定时器回调。
     * 它形成了闭包：记住了外部的 apiGet、setUsageTexts。
     * 每秒请求 /api/usage（noAuth=true），拿到后刷新界面文字。
     */
    const tick = async () => {
      try {
        const d = await apiGet("/api/usage", true);
        setUsageTexts(d);
      } catch (e) { /* 静默 */ }   // 计时失败不打扰用户，下次再试
    };
    tick();                                  // 先立即执行一次，避免等 1 秒
    usageTimer = setInterval(tick, 1000);    // 之后每秒执行
  }
  /*
   * setUsageTexts(d)：把 /api/usage 返回的数据写入页面。
   * 参数 d：形如 { session, total, session_cal, total_cal } 的对象。
   * 返回值：无。副作用：更新多个 DOM 文本和 title 属性。
   */
  function setUsageTexts(d) {
    // 登录页面板
    els.usageSession.textContent = d.session;
    els.usageTotal.textContent = d.total;
    els.usageSessionCal.textContent = d.session_cal || "";
    els.usageTotalCal.textContent = d.total_cal || "";
    // 标题栏（日历部分合并显示到 title 属性）
    els.barSession.textContent = d.session;
    els.barTotal.textContent = d.total;
    /*
     * filter(Boolean) 过滤掉 null/undefined/空串等“假值”，
     * 类似 Java Stream 的 filter(Objects::nonNull)。
     * join(" ") 用空格把数组拼成一个字符串。
     */
    const cal = [d.session_cal, d.total_cal].filter(Boolean).join(" ");
    // 更新标题栏（页面标题不刷，避免闪烁；只更新提示）
    els.usagePanel.title = cal || "";
  }

  // ---------- 目录浏览 ----------
  /*
   * showLoading(v)：显示/隐藏“加载中”转圈。
   * 参数 v：true 显示，false 隐藏。
   * 显示加载时顺便隐藏“空目录”提示，避免两个提示同时出现。
   */
  function showLoading(v) {
    els.loading.style.display = v ? "block" : "none";
    if (v) els.empty.style.display = "none";
  }
  /*
   * showEmpty(v)：显示/隐藏“此目录为空”提示。
   * 参数 v：true 显示，false 隐藏。
   */
  function showEmpty(v) {
    els.empty.style.display = v ? "block" : "none";
  }

  /*
   * loadDir(path)：加载并渲染指定目录。
   * 参数 path：相对共享根目录的路径，"" 表示根目录。
   * 返回值：Promise<void>（调用方通常不 await，让它后台执行）。
   * 副作用：改状态、隐藏搜索栏、显示加载层、请求接口、渲染列表。
   */
  async function loadDir(path) {
    state.currentPath = path;
    state.searchMode = false;
    els.searchbar.style.display = "none";
    showLoading(true);
    try {
      // 中文/空格路径必须编码后再拼进查询参数，否则 URL 可能非法。
      const data = await apiGet("/api/list?path=" + encodeURIComponent(path));
      /*
       * 接口约定：data.ok 为 false 表示业务失败（HTTP 仍可能是 200）。
       * 此时显示错误并展示空状态，然后 return 结束函数。
       */
      if (!data.ok) { toast(data.error || "加载失败"); showEmpty(true); return; }
      renderDir(data);
    } catch (e) {
      // 网络错误或 401/423 等由 apiGet 抛出的异常
      toast(e.message || "加载失败");
      showEmpty(true);
    } finally {
      // 无论成功失败都要收起转圈
      showLoading(false);
    }
  }

  /*
   * renderDir(data)：把 /api/list 返回的数据渲染到主区域。
   * 参数 data：包含 rel（相对路径）、path（完整路径）、parent、
   *            entries（目录项数组，每项含 name/type/ext/size/mtime 等）。
   * 返回值：无。副作用：重建面包屑、路径栏和文件列表 DOM。
   */
  function renderDir(data) {
    renderBreadcrumb(data.rel || "", data.parent);
    renderPathbar(data.path || "");
    /*
     * filter(回调)：筛选数组，返回新数组（类似 Java Stream.filter）。
     * 箭头函数 e => e.type === "dir" 是“只有条件为真才保留”。
     * e 是当前元素的形参；type 为 "dir" 或 "file"。
     */
    const dirs = data.entries.filter(e => e.type === "dir");
    const files = data.entries.filter(e => e.type === "file");

    /*
     * innerHTML = "" 清空主区域原有内容。
     * 每次重新渲染都先清空，避免旧列表残留在页面上。
     */
    els.main.innerHTML = "";
    els.empty.style.display = (dirs.length + files.length) === 0 ? "block" : "none";

    // 分支：有文件夹时才创建“文件夹”区块
    if (dirs.length) {
      /*
       * createElement("div") 创建一个尚未挂到页面上的 div 元素，
       * 类似 Java new JPanel()，但还没 add 到容器。
       */
      const sec = document.createElement("div");
      sec.innerHTML = '<div class="section-title">📂 文件夹 (' + dirs.length + ')</div>';
      const grid = document.createElement("div");
      grid.className = "dirs";
      /*
       * forEach 遍历数组，对每个元素执行回调；没有返回值。
       * 回调里的 d 是当前目录对象，每次循环都会创建新的 card，
       * 并通过闭包让 card.onclick 记住对应的 d.name。
       */
      dirs.forEach(d => {
        const card = document.createElement("div");
        card.className = "dir-card";
        // d.name 来自服务端，必须 esc 转义后再拼 HTML，防止注入。
        card.innerHTML =
          '<div class="dir-icon">📁</div>' +
          '<div class="dir-name">' + esc(d.name) + '</div>' +
          '<div class="dir-count">点击进入</div>';
        /*
         * onclick 是元素的事件属性，赋一个函数即可。
         * 点击卡片时调用 enterDir(d.name)，进入该子目录。
         * 这里没有传参调用，而是“把函数保存起来”，点击时才执行。
         */
        card.onclick = () => enterDir(d.name);
        // appendChild 把子节点挂到父节点末尾（类似 Java 的 add）。
        grid.appendChild(card);
      });
      sec.appendChild(grid);
      els.main.appendChild(sec);
    }

    // 分支：有文件时才创建“文件”区块；具体网格/列表由 buildFileList 决定。
    if (files.length) {
      const sec = document.createElement("div");
      sec.innerHTML = '<div class="section-title">📄 文件 (' + files.length + ')</div>';
      sec.appendChild(buildFileList(files));
      els.main.appendChild(sec);
    }
  }

  /*
   * buildFileList(files)：根据当前视图模式构建文件列表 DOM。
   * 参数 files：文件对象数组。
   * 返回值：一个包含所有文件卡片的 div（尚未挂到页面）。
   * 副作用：只创建节点，不修改全局状态。
   */
  function buildFileList(files) {
    const wrap = document.createElement("div");
    // 分支一：网格视图（大图/图标方块）
    if (state.view === "grid") {
      wrap.className = "files-grid";
      files.forEach(f => {
        const item = document.createElement("div");
        item.className = "file-grid-item";
        /*
         * 只有“图片类扩展名”且服务端标记可预览时才加载缩略图。
         * f.preview && ... 是逻辑与：前面为真才计算后面。
         */
        const isThumb = f.preview && THUMB_EXTS.indexOf(f.ext) >= 0;
        /*
         * 三元运算选择 inner 的 HTML：
         * 图片 -> <img>（loading="lazy" 让浏览器延迟加载，节省流量）；
         * 其他 -> 显示 emoji 图标。
         */
        const inner = isThumb
          ? '<img class="thumb" loading="lazy" src="' + fileUrl(statePath(f.name), "thumb=1") + '" alt="">'
          : '<div class="file-icon">' + fileTypeIcon(f.ext) + '</div>';
        // GIF 额外加一个角标；非 GIF 时追加空串。
        item.innerHTML = inner +
          '<div class="name">' + esc(f.name) + '</div>' +
          (f.ext === ".gif" ? '<div class="badge">GIF</div>' : "");
        item.onclick = () => openPreview(f);
        wrap.appendChild(item);
      });
    } else {
      // 分支二：列表视图（一行一个文件，带大小/时间/下载按钮）
      wrap.className = "files-list";
      files.forEach(f => {
        const row = document.createElement("div");
        row.className = "file-row";
        const url = fileUrl(statePath(f.name));
        row.innerHTML =
          '<div class="f-icon">' + fileTypeIcon(f.ext) + '</div>' +
          '<div class="f-info">' +
          '  <div class="f-name">' + esc(f.name) + '</div>' +
          '  <div class="f-meta">' + fmtSize(f.size) + ' · ' + fmtTime(f.mtime) + '</div>' +
          '</div>' +
          '<div class="f-actions">' +
          '  <button class="icon-btn" data-act="dl" title="下载">⬇</button>' +
          '</div>';
        /*
         * querySelector 在 row 内部查找：
         * 点名称区域 -> 打开预览；点下载按钮 -> 触发下载。
         */
        row.querySelector(".f-info").onclick = () => openPreview(f);
        row.querySelector('[data-act="dl"]').onclick = (e) => {
          /*
           * 阻止事件冒泡（bubbling）：否则点下载也会冒泡到 row，
           * 可能同时触发预览。类似 Java 事件监听器里 consume() 事件。
           */
          e.stopPropagation();
          /*
           * 创建临时 <a download> 并程序化点击，是浏览器常用的
           * “触发下载”技巧；download 属性建议保存的文件名。
           * 用完立即 remove()，不留在页面上。
           */
          const a = document.createElement("a");
          a.href = url; a.download = f.name;
          document.body.appendChild(a); a.click(); a.remove();
        };
        wrap.appendChild(row);
      });
    }
    return wrap;
  }

  /*
   * statePath(name)：把“当前目录 + 文件名”拼成相对路径。
   * 参数 name：文件名。
   * 返回值：如 "docs/a.txt"；当前在根目录时直接返回 "a.txt"。
   * 正则 /\/+$/ 表示“结尾的一个或多个斜杠”，替换成空串，
   * 防止出现双斜杠（类似 Java 的 replaceAll("/+$", "")）。
   */
  function statePath(name) {
    const p = state.currentPath.replace(/\/+$/, "");
    return p ? p + "/" + name : name;
  }
  /*
   * fmtTime(ts)：把“秒级时间戳”格式化成 yyyy-MM-dd HH:mm。
   * 参数 ts：服务端返回的 mtime（秒），0/空则返回空串。
   * 返回值：格式化字符串。
   * new Date(毫秒) 创建日期对象；因为 ts 是秒，所以乘以 1000。
   * padStart(2, "0") 在左侧补 0（如 9 -> "09"），
   * 类似 Java 的 String.format("%02d", n)。
   */
  function fmtTime(ts) {
    if (!ts) return "";
    const d = new Date(ts * 1000);
    const p = n => String(n).padStart(2, "0");
    return d.getFullYear() + "-" + p(d.getMonth() + 1) + "-" + p(d.getDate()) +
      " " + p(d.getHours()) + ":" + p(d.getMinutes());
  }
  /*
   * enterDir(name)：进入子目录。
   * 参数 name：子目录名。
   * 副作用：把当前路径压入返回栈，然后加载新目录。
   * 数组 push/pop 相当于 Java Deque 的 addLast/removeLast。
   */
  function enterDir(name) {
    state.stack.push(state.currentPath);
    loadDir(statePath(name));
  }
  /*
   * goBack()：处理“返回上一级”按钮。
   * 优先级：搜索模式 -> 关闭搜索；预览打开 -> 关闭预览；
   *        否则从目录栈弹出一层，栈空则回根目录。
   * 参数/返回值：无。
   */
  function goBack() {
    // 分支一：正在搜索，返回键先退出搜索
    if (state.searchMode) { closeSearch(); return; }
    // 分支二：预览层打开，返回键先关闭预览
    if (state.previewOpen) { closePreview(); return; }
    /*
     * pop() 取出并删除数组最后一个元素；空数组时返回 undefined。
     * 这里用 != null 判断，既排除 null 也排除 undefined。
     */
    const prev = state.stack.pop();
    if (prev != null) loadDir(prev);
    else loadDir("");
  }

  /*
   * renderBreadcrumb(rel)：根据相对路径渲染面包屑导航。
   * 参数 rel：如 "docs/2024"，根目录时为空串。
   * 返回值：无。副作用：重建面包屑并控制返回按钮显隐。
   */
  function renderBreadcrumb(rel) {
    els.breadcrumb.innerHTML = "";
    /*
     * 先把路径按 / 拆开；filter(Boolean) 去掉空字符串，
     * 处理 "a//b" 或首尾斜杠等边界情况。
     */
    const parts = rel ? rel.split("/").filter(Boolean) : [];
    const home = document.createElement("span");
    // 根目录时给“首页”加上 current 类，用于高亮（样式在 CSS 中）。
    home.className = "crumb" + (parts.length === 0 ? " current" : "");
    home.textContent = "🏠 首页";
    // 点首页：清空返回栈并回到根目录。
    home.onclick = () => { state.stack = []; loadDir(""); };
    els.breadcrumb.appendChild(home);

    let acc = "";   // 累加已遍历的路径片段，得到可点击的中间路径
    /*
     * forEach 的第二个参数 i 是下标（从 0 开始）。
     * 对每一层目录，依次插入分隔符“›”和目录名。
     */
    parts.forEach((p, i) => {
      const sep = document.createElement("span");
      sep.className = "sep"; sep.textContent = "›";
      els.breadcrumb.appendChild(sep);
      const c = document.createElement("span");
      c.className = "crumb" + (i === parts.length - 1 ? " current" : "");
      c.textContent = p;
      // 最后一级是当前目录，不需要点击跳转；其他层级可点击。
      if (i < parts.length - 1) {
        acc = acc ? acc + "/" + p : p;
        /*
         * 把 acc 的当前值复制到局部常量 target。
         * 这样回调里的 target 不会被后续循环改变（闭包捕获的是变量，
         * 但每个回调都有自己的 target 常量，类似 Java 的 effectively final）。
         */
        const target = acc;
        c.onclick = () => { state.stack = []; loadDir(target); };
      }
      els.breadcrumb.appendChild(c);
    });
    /*
     * 三种情况显示返回按钮：有历史栈、不在根目录、或处于搜索模式。
     * 条件用 || 连接，任何一个为真就显示 inline-flex。
     */
    els.btnBack.style.display =
      (state.stack.length > 0 || parts.length > 0 || state.searchMode) ? "inline-flex" : "none";
  }
  /*
   * renderPathbar(fullPath)：显示服务端返回的完整路径。
   * 参数 fullPath：完整路径字符串。
   * 返回值：无。用 esc 转义后拼进 innerHTML。
   */
  function renderPathbar(fullPath) {
    els.pathbar.innerHTML = '<span>📍</span><span class="path-chip">' + esc(fullPath) + '</span>';
  }

  // ---------- 预览 ----------
  /*
   * openPreview(f)：打开文件预览弹层。
   * 参数 f：文件对象（name、ext、preview 等）。
   * 返回值：无。
   * 副作用：显示全屏遮罩、根据类型生成 <img>/<video>/<audio>/文本内容、
   * 生成下载按钮和“新窗口播放”按钮。
   */
  function openPreview(f) {
    state.previewOpen = true;
    const url = fileUrl(statePath(f.name));
    const ext = f.ext || "";
    els.overlayTitle.textContent = f.name;
    els.overlayBody.innerHTML = "";
    els.overlay.style.display = "flex";

    let body = "";              // 预览区要插入的 HTML
    let showDownload = true;    // 是否显示下载按钮（当前始终为 true）

    // 分支一：图片 -> 用 <img> 直接显示
    if (THUMB_EXTS.indexOf(ext) >= 0) {
      body = '<img src="' + url + '" alt="">';
      // 分支二：视频 -> <video controls autoplay playsinline>
      // controls 显示播放控件；autoplay 自动播放；playsinline 让手机内联播放。
    } else if ([".mp4", ".mkv", ".webm", ".mov", ".ts", ".avi", ".m4v", ".flv", ".wmv"].includes(ext)) {
      body = '<video src="' + url + '" controls autoplay playsinline></video>';
      // 分支三：音频 -> <audio controls autoplay>
    } else if ([".mp3", ".wav", ".ogg", ".m4a", ".aac", ".flac"].includes(ext)) {
      body = '<audio src="' + url + '" controls autoplay></audio>';
      // 分支四：文本类 -> 先占位，再用 fetch 异步读取内容
    } else if ([".txt", ".md", ".log", ".csv", ".json", ".xml", ".yml", ".yaml", ".ini", ".conf"].includes(ext)) {
      body = '<div class="text-view" id="textView">加载中…</div>';
      /*
       * 这里用 Promise 链而不是 async/await：
       * fetch(url) 返回 Promise<Response>；
       * .then(r => r.text()) 把响应转成文本（返回新的 Promise）；
       * 下一个 .then(t => ...) 拿到文本；
       * .catch(...) 统一处理前面任一环节的失败。
       * 这种链式写法和 Java CompletableFuture 的 thenApply 很像。
       */
      fetch(url).then(r => r.text()).then(t => {
        const tv = document.getElementById("textView");
        /*
         * 超大文本只显示前 500000 个字符，避免浏览器卡死；
         * slice(0, n) 类似 Java 的 substring(0, n)。
         */
        if (tv) tv.textContent = t.length > 500000 ? t.slice(0, 500000) + "\n\n…（内容过长，已截断）" : t;
      }).catch(() => {
        const tv = document.getElementById("textView");
        if (tv) tv.textContent = "文本加载失败";
      });
    } else {
      // 分支五：其他类型 -> 提示无法在线预览
      body = '<div style="text-align:center;color:#94a3b8;padding:30px">' +
             '该文件类型无法在线预览<br><br><span style="font-size:48px">📄</span></div>';
    }

    els.overlayBody.innerHTML = body;

    let actions = "";
    // showDownload 为 true 时生成下载链接（download 属性让浏览器直接保存）。
    if (showDownload) {
      actions = '<a class="btn download" href="' + url + '" download="' + esc(f.name) + '">⬇ 下载</a>';
    }
    /*
     * 正则 /\.(mp4|...)$/i 判断文件名是否以这些媒体扩展名结尾；
     * i 表示忽略大小写。test(字符串) 返回布尔值（类似 String.matches）。
     * 若匹配，追加“新窗口播放”链接，target="_blank" 表示新标签页打开。
     */
    if (/\.(mp4|mkv|webm|mp3|wav|ogg|m4a|flac|aac|m4v|mov|ts|avi|flv|wmv)$/i.test(f.name)) {
      actions += '<a class="btn" href="' + url + '" target="_blank">↗ 新窗口播放</a>';
    }
    els.overlayActions.innerHTML = actions;
  }
  /*
   * closePreview()：关闭预览弹层。
   * 参数/返回值：无。
   * 副作用：隐藏遮罩、暂停正在播放的音视频、清空内容（释放资源）。
   * pause() 是媒体元素的方法，暂停后不会继续占用解码/声音。
   */
  function closePreview() {
    state.previewOpen = false;
    els.overlay.style.display = "none";
    const v = els.overlayBody.querySelector("video");
    const a = els.overlayBody.querySelector("audio");
    if (v) v.pause();
    if (a) a.pause();
    els.overlayBody.innerHTML = "";
    els.overlayActions.innerHTML = "";
  }

  // ---------- 搜索 ----------
  /*
   * openSearch()：进入搜索模式并显示搜索框。
   * 参数/返回值：无。focus() 让输入框自动获得光标。
   */
  function openSearch() {
    state.searchMode = true;
    els.searchbar.style.display = "flex";
    els.searchInput.focus();
    els.btnBack.style.display = "inline-flex";
  }
  /*
   * closeSearch()：退出搜索模式。
   * 参数/返回值：无。
   * 副作用：隐藏并清空输入框，重新加载当前目录以恢复列表。
   */
  function closeSearch() {
    state.searchMode = false;
    els.searchbar.style.display = "none";
    els.searchInput.value = "";
    loadDir(state.currentPath);
  }
  /*
   * searchTimer 保存“防抖”定时器编号。
   * 防抖（debounce）：用户每输入一个字符都会触发 input 事件，
   * 如果立刻请求服务端会产生大量请求。这里改为“停止输入 350ms 后
   * 才真正搜索”，期间再次输入会取消上一个定时器。
   */
  let searchTimer = null;
  /*
   * 监听输入框的 input 事件（内容变化时触发）。
   * 回调读取当前关键词，取消旧定时器，再设置新的延迟搜索。
   */
  els.searchInput.addEventListener("input", () => {
    const q = els.searchInput.value.trim();
    clearTimeout(searchTimer);
    // 关键词为空：清空结果，不再发请求。
    if (!q) { els.main.innerHTML = ""; return; }
    /*
     * setTimeout 的回调是 async，因此 350ms 后执行异步搜索。
     * 注意 q 是在设置定时器时捕获的闭包变量，搜索的就是当时的输入。
     */
    searchTimer = setTimeout(async () => {
      showLoading(true);
      try {
        const data = await apiGet("/api/search?q=" + encodeURIComponent(q));
        // results 可能缺省，用 || [] 兜底成空数组。
        renderSearchResults(data.results || []);
      } catch (e) {
        toast("搜索失败：" + e.message);
      } finally {
        showLoading(false);
      }
    }, 350);
  });
  /*
   * 阻止在搜索框按回车时提交/刷新页面。
   * keydown 事件带键盘信息，e.key 是键名（"Enter"、"Escape" 等）。
   */
  els.searchInput.addEventListener("keydown", (e) => {
    if (e.key === "Enter") { e.preventDefault(); }
  });

  /*
   * renderSearchResults(results)：渲染搜索结果列表。
   * 参数 results：数组，每项至少包含 rel（相对路径）。
   * 返回值：无。副作用：重建 main 内容与空状态提示。
   */
  function renderSearchResults(results) {
    els.main.innerHTML = "";
    els.empty.style.display = "none";
    // 分支一：没有结果 -> 显示“未找到匹配的文件”
    if (!results.length) {
      els.empty.style.display = "block";
      els.empty.innerHTML = '<div class="empty-icon">🔍</div><div>未找到匹配的文件</div>';
      return;
    }
    // 有结果时把空状态文案恢复成默认，供下次目录为空时使用。
    els.empty.innerHTML = '<div class="empty-icon">📂</div><div>此目录为空</div>';
    const sec = document.createElement("div");
    const title = document.createElement("div");
    title.className = "section-title";
    title.textContent = "🔍 找到 " + results.length + " 个结果";
    sec.appendChild(title);

    results.forEach(r => {
      const row = document.createElement("div");
      row.className = "search-result";
      /*
       * 取扩展名：先按 "." 分割成数组，pop() 取最后一段，再补一个点。
       * 例如 "docs/a.jpg" -> "jpg" -> ".jpg"。
       */
      const ext = "." + (r.rel.split(".").pop() || "");
      row.innerHTML =
        '<div class="sr-icon">' + fileTypeIcon(ext) + '</div>' +
        '<div class="sr-info">' +
        '  <div class="sr-name">' + esc(r.rel.split("/").pop()) + '</div>' +
        '  <div class="sr-path">' + esc(r.rel) + '</div>' +
        '</div>' +
        '<div class="sr-arrow">›</div>';
      /*
       * 点击结果：跳到该文件所在目录。
       * split("/") 得到路径片段，slice(0, -1) 去掉文件名，
       * join("/") 拼回目录路径（类似 Java List.subList + String.join）。
       * 搜索结果可能跨目录，所以清空返回栈，避免返回逻辑混乱。
       */
      row.onclick = () => {
        const parts = r.rel.split("/");
        const dir = parts.slice(0, -1).join("/");
        state.stack = [];
        loadDir(dir);
      };
      sec.appendChild(row);
    });
    els.main.appendChild(sec);
  }

  // ---------- 视图切换 ----------
  /*
   * 点击“切换视图”按钮：在 grid（网格）和 list（列表）之间切换。
   * 切换后写入 localStorage，并立即重新渲染当前目录。
   */
  els.btnView.addEventListener("click", () => {
    state.view = state.view === "grid" ? "list" : "grid";
    localStorage.setItem("lfs_view", state.view);
    els.btnView.textContent = state.view === "grid" ? "▦" : "☰";
    loadDir(state.currentPath);
  });

  // ---------- 其它事件 ----------
  /*
   * 这里把已有函数直接作为事件回调传入（不写括号）：
   * addEventListener(名字, 函数引用)，事件发生时浏览器调用它，
   * 并把事件对象作为第一个参数传入（goBack 不需要参数，会忽略）。
   */
  els.btnBack.addEventListener("click", goBack);
  els.btnSearch.addEventListener("click", openSearch);
  els.btnSearchClose.addEventListener("click", closeSearch);
  els.btnClosePreview.addEventListener("click", closePreview);
  /*
   * 点预览层黑色背景关闭预览；点内容区域（图片/视频）不关闭。
   * 判断依据仍是 e.target 是否为遮罩本身。
   */
  els.overlay.addEventListener("click", (e) => {
    if (e.target === els.overlay) closePreview();
  });
  /*
   * popstate：浏览器前进/后退（或手机返回手势）时触发。
   * 如果预览开着先关预览，否则按目录栈返回上一级。
   * 注意这里只是“模拟”返回，没有真正操作浏览器历史记录。
   */
  window.addEventListener("popstate", () => {
    if (state.previewOpen) closePreview();
    else goBack();
  });

  // ---------- 启动 ----------
  // 优先处理二维码参数：扫码进入无需账号密码；否则尝试本地已保存的会话。
  /*
   * 这是一个“立即执行的 async 箭头函数”。因为函数内部要 await，
   * 必须声明成 async；写成 (async () => { ... })() 可以立刻运行。
   * 执行顺序：先尝试二维码登录；若地址栏没有 qr 参数（返回 false），
   * 再用本地 token 尝试自动登录。
   */
  (async () => {
    const handledQr = await tryQrLogin();
    if (!handledQr) await tryAutoLogin();
  })();
})();
