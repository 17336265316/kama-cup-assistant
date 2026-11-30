package cn.kmc.pro;

import org.json.JSONArray;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

/**
 * 轻量 HTTP 服务器 + 题目抓取池。
 *
 * <p>只用 JDK 标准库，不依赖 AndroidX / okhttp / gson / NanoHTTPD。
 * JDK 部分（Socket、线程池、NetworkInterface）在 Android 上全部可用。
 *
 * <h3>用法一：把题目喂进来（答题线程里调用，任意线程安全）</h3>
 * <pre>
 *   MiniHttpServer.add(stem, opts, result);            // opts 是 org.json.JSONArray
 *   MiniHttpServer.add(stem, new String[]{"A选项","B选项"}, "A");
 *   MiniHttpServer.add("题干", java.util.Arrays.asList("x","y"), "B");
 *   MiniHttpServer.add(question);                      // 已有实体类时
 * </pre>
 *
 * <h3>用法二：开服务器（建议在 Activity.onCreate / 答题开始时调用一次）</h3>
 * <pre>
 *   MiniHttpServer srv = new MiniHttpServer();
 *   String url = srv.start();          // 返回 "http://192.168.1.5:8080/" ，失败返回 null
 *   ...
 *   srv.stop();                        // onDestroy 里停掉
 * </pre>
 *
 * <p>注意：ServerSocket 的 bind() 在 Android 主线程会抛
 * NetworkOnMainThreadException，所以 start() 内部把 bind 放到后台线程做，
 * 主线程只做一个最多 1.5 秒的结果等待 —— 不会 ANR，也不会抛异常。
 *
 * <h3>路由</h3>
 * <ul>
 *   <li>GET /              → 网页（题数 + 下载按钮 + 实时预览）</li>
 *   <li>GET /api/questions → {"count":N,"items":[{...}]}</li>
 *   <li>GET /api/ping      → {"ok":true,"count":N}</li>
 * </ul>
 * 全部带 CORS 头；端口 8080 被占自动换 8081 / 8082 / 8083。
 */
public class MiniHttpServer {

    // ==================================================================
    // 一、题目抓取池（静态，线程安全）
    // ==================================================================

    /** 一道题。字段名和电脑端 SQLite 的列一一对应，导出时直接映射。 */
    public static class Question {
        public int id;
        public String cat = "";              // 分类，可为空
        public String q = "";                // 题干
        public String ans = "";              // 正确答案，字母串，如 "C" 或 "ABD"
        public String[] opts = new String[]{"", "", "", ""}; // A/B/C/D 文本
        public String src = "app";           // 来源标记
    }

    /** 上限，防止长时间答题把内存吃光 */
    private static final int MAX_QUESTIONS = 5000;

    /** 按归一化题干去重，保持插入顺序 */
    private static final LinkedHashMap<String, Question> POOL =
            new LinkedHashMap<String, Question>();

    private static int seq = 0;

    // ------------------------------------------------------------------
    // 数据入口
    // ------------------------------------------------------------------

    /** MainActivity 里 opts 就是 JSONArray，直接丢进来即可。 */
    public static void add(String stem, JSONArray opts, String answer) {
        if (opts == null) {
            add(stem, (String[]) null, answer);
            return;
        }
        String[] a = new String[opts.length()];
        for (int i = 0; i < a.length; i++) a[i] = opts.optString(i, "");
        add(stem, a, answer);
    }

    public static void add(String stem, List<String> opts, String answer) {
        String[] a = null;
        if (opts != null) {
            a = new String[opts.size()];
            for (int i = 0; i < a.length; i++) a[i] = opts.get(i);
        }
        add(stem, a, answer);
    }

    public static void add(String stem, String[] opts, String answer) {
        Question q = new Question();
        q.q = stem == null ? "" : stem.trim();
        q.ans = answer == null ? "" : answer.trim().toUpperCase(Locale.ROOT);
        q.opts = padTo4(opts);
        add(q);
    }

    /** 通用入口：已有自己的实体类时，new 一个 Question 填好字段传进来。 */
    public static void add(Question q) {
        if (q == null) return;
        String stem = q.q == null ? "" : q.q.trim();
        if (stem.isEmpty()) return;
        String key = norm(stem);
        if (key.isEmpty()) return;

        String ans = q.ans == null ? "" : q.ans.trim().toUpperCase(Locale.ROOT);
        String[] opts = padTo4(q.opts);

        synchronized (POOL) {
            Question old = POOL.get(key);
            if (old != null) {
                // 同一题：只补充，不用空值覆盖已有内容
                if (!ans.isEmpty()) old.ans = ans;
                for (int i = 0; i < 4; i++) {
                    if (opts[i] != null && !opts[i].trim().isEmpty()) old.opts[i] = opts[i].trim();
                }
                if (old.cat.isEmpty() && q.cat != null) old.cat = q.cat;
                if (old.src.isEmpty() && q.src != null) old.src = q.src;
                return;
            }
            Question it = new Question();
            it.id = ++seq;
            it.cat = q.cat == null ? "" : q.cat;
            it.q = stem;
            it.ans = ans;
            it.opts = opts;
            it.src = q.src == null || q.src.isEmpty() ? "app" : q.src;
            POOL.put(key, it);
            // 超上限丢最早的
            while (POOL.size() > MAX_QUESTIONS) {
                String first = POOL.keySet().iterator().next();
                POOL.remove(first);
            }
        }
    }

    /** 当前题库里的题数（已去重）。 */
    public static int size() {
        synchronized (POOL) {
            return POOL.size();
        }
    }

    public static void clear() {
        synchronized (POOL) {
            POOL.clear();
            seq = 0;
        }
    }

    /** 深拷贝快照，序列化时不会被答题线程并发改动。 */
    public static List<Question> snapshot() {
        List<Question> out = new ArrayList<Question>();
        synchronized (POOL) {
            for (Question q : POOL.values()) {
                Question c = new Question();
                c.id = q.id;
                c.cat = q.cat;
                c.q = q.q;
                c.ans = q.ans;
                c.opts = new String[]{q.opts[0], q.opts[1], q.opts[2], q.opts[3]};
                c.src = q.src;
                out.add(c);
            }
        }
        return out;
    }

    private static String[] padTo4(String[] src) {
        String[] r = new String[]{"", "", "", ""};
        if (src == null) return r;
        for (int i = 0; i < 4 && i < src.length; i++) {
            r[i] = src[i] == null ? "" : src[i].trim();
        }
        return r;
    }

    /**
     * 题干归一化。必须和电脑端 receive_questions.py 的 norm() 完全一致，
     * 否则两边算出的 qnorm 不同，去重就失效了。
     * 规则：NFKC → 去掉所有空白/零宽字符 → 全角标点转半角 → 小写。
     */
    public static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFKC);
        StringBuilder sb = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char c = n.charAt(i);
            if (isBlank(c)) continue;
            switch (c) {
                case '（': c = '('; break;
                case '）': c = ')'; break;
                case '，': c = ','; break;
                case '。': c = '.'; break;
                case '：': c = ':'; break;
                case '；': c = ';'; break;
                case '？': c = '?'; break;
                case '！': c = '!'; break;
                case '、': c = ','; break;
                case '“': case '”': c = '"'; break;
                case '‘': case '’': c = '\''; break;
                case '《': c = '<'; break;
                case '》': c = '>'; break;
                case '—': case '－': c = '-'; break;
                case '％': c = '%'; break;
                default: break;
            }
            sb.append(c);
        }
        return sb.toString().trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isBlank(char c) {
        switch (c) {
            case ' ': case '\t': case '\n': case '\r': case '\f': case '\u000b':
            case '\u00a0':   // NBSP
            case '\u3000':   // 全角空格
            case '\u2002':   // EN SPACE
            case '\u2003':   // EM SPACE
            case '\u200b':   // 零宽空格
            case '\ufeff':   // BOM
            case '\u2007':   // 数字空格
            case '\u202f':   // 窄 NBSP
            case '\u0085':   // NEL
                return true;
            default:
                return Character.isWhitespace(c);
        }
    }

    // ------------------------------------------------------------------
    // JSON 拼装（手写，不用 gson）
    // ------------------------------------------------------------------

    /** {"count":N,"items":[...]} */
    public static String toJson() {
        List<Question> list = snapshot();
        StringBuilder sb = new StringBuilder(1024 + list.size() * 300);
        sb.append("{\"count\":").append(list.size()).append(",\"items\":[");
        for (int i = 0; i < list.size(); i++) {
            Question q = list.get(i);
            if (i > 0) sb.append(',');
            sb.append('{');
            sb.append("\"id\":").append(q.id).append(',');
            sb.append("\"cat\":");
            quote(sb, q.cat);
            sb.append(",\"q\":");
            quote(sb, q.q);
            sb.append(",\"ans\":");
            quote(sb, q.ans);
            sb.append(",\"a\":");
            quote(sb, q.opts[0]);
            sb.append(",\"b\":");
            quote(sb, q.opts[1]);
            sb.append(",\"c\":");
            quote(sb, q.opts[2]);
            sb.append(",\"d\":");
            quote(sb, q.opts[3]);
            sb.append(",\"src\":");
            quote(sb, q.src);
            sb.append(",\"opts\":[");
            int n = 0;
            for (int k = 0; k < 4; k++) {
                if (q.opts[k] == null || q.opts[k].isEmpty()) continue;
                if (n++ > 0) sb.append(',');
                quote(sb, q.opts[k]);
            }
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static void quote(StringBuilder sb, String s) {
        sb.append('"');
        if (s == null) s = "";
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                default:
                    if (c < 0x20 || c == 0x7f) {
                        String hex = Integer.toHexString(c);
                        sb.append("\\u");
                        for (int k = hex.length(); k < 4; k++) sb.append('0');
                        sb.append(hex);
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    // ==================================================================
    // 二、HTTP 服务器本体
    // ==================================================================

    /** 日志回调，方便把状态贴到界面上；不要在里面做耗时操作。 */
    public interface Listener {
        void onLog(String msg);
    }

    private static final int DEFAULT_PORT = 8080;
    private static final int[] FALLBACK_PORTS = {8081, 8082, 8083};
    private static final int POOL_SIZE = 8;

    private volatile ServerSocket serverSocket;
    private volatile boolean running;
    private volatile int port = DEFAULT_PORT;
    private volatile String baseUrl;
    private volatile Thread loopThread;
    private volatile CountDownLatch bindLatch;
    private ExecutorService pool;
    private Listener listener;
    private int preferPort = DEFAULT_PORT;

    public MiniHttpServer() {
    }

    public MiniHttpServer(int preferPort) {
        if (preferPort > 0 && preferPort < 65536) this.preferPort = preferPort;
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /**
     * 启动服务器（可在主线程调用）。
     *
     * @return "http://192.168.x.x:8080/" ；四个端口都被占时返回 null
     */
    public String start() {
        synchronized (this) {
            if (running) return baseUrl;
            pool = Executors.newFixedThreadPool(POOL_SIZE, new ThreadFactory() {
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "kmc-http-worker");
                    t.setDaemon(true);
                    return t;
                }
            });
            bindLatch = new CountDownLatch(1);
            running = true;
            Thread t = new Thread(new Runnable() {
                public void run() {
                    serve();
                }
            }, "kmc-http-accept");
            t.setDaemon(true);
            loopThread = t;
            t.start();
        }
        try {
            // 只等 bind 结果，不等整个生命周期；1.5s 足够局域网 bind，也不会 ANR
            CountDownLatch l = bindLatch;
            if (l != null) l.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return baseUrl;
    }

    /** 停止服务器并释放端口。可重复调用。 */
    public void stop() {
        Thread t;
        synchronized (this) {
            if (!running && serverSocket == null) return;
            running = false;
            closeQuietly(serverSocket);
            serverSocket = null;
            if (pool != null) {
                pool.shutdownNow();
                pool = null;
            }
            t = loopThread;
            loopThread = null;
        }
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(800);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        log("题库服务已停止");
    }

    public boolean isRunning() {
        return running;
    }

    public int port() {
        return port;
    }

    /** 形如 http://192.168.1.5:8080/ ；未启动时也能算出来给界面预览。 */
    public String getBaseUrl() {
        String u = baseUrl;
        if (u != null) return u;
        return "http://" + lanIp() + ":" + port + "/";
    }

    /** 本机局域网 IP；找不到私网地址时退回 127.0.0.1。 */
    public String getLanIp() {
        return lanIp();
    }

    // ------------------------------------------------------------------
    // accept 循环 + 端口回退
    // ------------------------------------------------------------------

    private void serve() {
        ServerSocket sock = null;
        int bound = -1;
        try {
            for (int p : candidatePorts()) {
                ServerSocket s = null;
                try {
                    s = new ServerSocket();
                    s.setReuseAddress(true);
                    s.bind(new InetSocketAddress("0.0.0.0", p), 32);
                    sock = s;
                    bound = p;
                    break;
                } catch (Exception e) {
                    closeQuietly(s);
                    log("端口 " + p + " 不可用（" + e.getClass().getSimpleName() + "），尝试下一个");
                }
            }
            if (sock == null) {
                log("8080-8083 全部被占用，题库服务未启动");
                running = false;
                return;
            }
            serverSocket = sock;
            port = bound;
            String ip = lanIp();
            baseUrl = "http://" + ip + ":" + bound + "/";
            log("题库服务已启动：" + baseUrl + " （题目 " + size() + " 道）");

            while (running) {
                Socket c;
                try {
                    c = sock.accept();
                } catch (Exception e) {
                    if (!running) break;
                    continue;
                }
                ExecutorService ex = pool;
                if (ex == null) {
                    closeQuietly(c);
                    break;
                }
                try {
                    ex.execute(new Conn(c));
                } catch (Exception e) {
                    closeQuietly(c);   // 池已关闭
                }
            }
        } catch (Throwable t) {
            log("服务异常：" + t);
        } finally {
            CountDownLatch l = bindLatch;
            if (l != null) l.countDown();
            closeQuietly(serverSocket);
            serverSocket = null;
            running = false;
            ExecutorService ex = pool;
            if (ex != null) ex.shutdownNow();
        }
    }

    private List<Integer> candidatePorts() {
        List<Integer> ports = new ArrayList<Integer>();
        ports.add(preferPort);
        ports.add(DEFAULT_PORT);
        for (int p : FALLBACK_PORTS) ports.add(p);
        // 去重但保留顺序
        LinkedHashMap<Integer, Boolean> uniq = new LinkedHashMap<Integer, Boolean>();
        for (Integer p : ports) uniq.put(p, Boolean.TRUE);
        return new ArrayList<Integer>(uniq.keySet());
    }

    // ------------------------------------------------------------------
    // 单个连接
    // ------------------------------------------------------------------

    private final class Conn implements Runnable {
        private final Socket s;

        Conn(Socket s) {
            this.s = s;
        }

        public void run() {
            try {
                s.setSoTimeout(8000);
                s.setTcpNoDelay(true);
                InputStream in = new BufferedInputStream(s.getInputStream(), 2048);
                String requestLine = readLine(in, 2048);
                if (requestLine == null || requestLine.isEmpty()) return;

                String[] parts = requestLine.split(" ");
                if (parts.length < 2) {
                    send(400, "text/plain; charset=utf-8", bytes("bad request"), null);
                    return;
                }
                String method = parts[0].toUpperCase(Locale.ROOT);
                String target = parts[1];

                // 读完头部（顺带拿到 Content-Length 把 body 读掉，避免 RST）
                int contentLength = 0;
                for (int i = 0; i < 64; i++) {
                    String h = readLine(in, 8192);
                    if (h == null || h.isEmpty()) break;
                    int colon = h.indexOf(':');
                    if (colon > 0) {
                        String name = h.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                        if ("content-length".equals(name)) {
                            try {
                                contentLength = Integer.parseInt(h.substring(colon + 1).trim());
                            } catch (NumberFormatException ignore) {
                            }
                        }
                    }
                }
                if (contentLength > 0 && contentLength <= 65536) {
                    byte[] skip = new byte[contentLength];
                    int off = 0;
                    while (off < contentLength) {
                        int n = in.read(skip, off, contentLength - off);
                        if (n < 0) break;
                        off += n;
                    }
                }

                String path = target;
                String query = "";
                int qi = target.indexOf('?');
                if (qi >= 0) {
                    path = target.substring(0, qi);
                    query = target.substring(qi + 1);
                }
                if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);

                // CORS 预检
                if ("OPTIONS".equals(method)) {
                    send(204, "text/plain; charset=utf-8", new byte[0], null);
                    return;
                }
                if (!"GET".equals(method) && !"HEAD".equals(method)) {
                    send(405, "application/json; charset=utf-8",
                            bytes("{\"ok\":false,\"error\":\"method not allowed\"}"), null);
                    return;
                }

                if ("/".equals(path) || "/index.html".equals(path)) {
                    send(200, "text/html; charset=utf-8", bytes(html()), null);
                } else if ("/api/questions".equals(path)) {
                    String extra = query.contains("download") || query.contains("dl=1")
                            ? "Content-Disposition: attachment; filename=\"questions.json\"\r\n"
                            : null;
                    send(200, "application/json; charset=utf-8", bytes(toJson()), extra);
                } else if ("/api/ping".equals(path)) {
                    String body = "{\"ok\":true,\"count\":" + size()
                            + ",\"port\":" + port
                            + ",\"url\":\"" + getBaseUrl() + "\"}";
                    send(200, "application/json; charset=utf-8", bytes(body), null);
                } else if ("/favicon.ico".equals(path)) {
                    send(204, "text/plain; charset=utf-8", new byte[0], null);
                } else {
                    send(404, "application/json; charset=utf-8",
                            bytes("{\"ok\":false,\"error\":\"not found\"}"), null);
                }
            } catch (Exception e) {
                // 一个连接出错不影响别的
            } finally {
                closeQuietly(s);
            }
        }

        private void send(int code, String contentType, byte[] body, String extraHeaders) throws IOException {
            OutputStream out = s.getOutputStream();
            StringBuilder h = new StringBuilder(256);
            h.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
            h.append("Content-Type: ").append(contentType).append("\r\n");
            h.append("Content-Length: ").append(body.length).append("\r\n");
            h.append("Cache-Control: no-store\r\n");
            h.append("Connection: close\r\n");
            h.append("Access-Control-Allow-Origin: *\r\n");
            h.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n");
            h.append("Access-Control-Allow-Headers: *\r\n");
            h.append("Access-Control-Max-Age: 86400\r\n");
            if (extraHeaders != null) h.append(extraHeaders);
            h.append("\r\n");
            out.write(h.toString().getBytes("ISO-8859-1"));
            out.write(body);
            out.flush();
        }

        private String reason(int code) {
            switch (code) {
                case 200: return "OK";
                case 204: return "No Content";
                case 400: return "Bad Request";
                case 404: return "Not Found";
                case 405: return "Method Not Allowed";
                default:  return "OK";
            }
        }
    }

    /** 按字节读一行（ISO-8859-1 语义，HTTP 头就是这么定的），返回不含 CRLF 的内容。 */
    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(128);
        int c;
        boolean any = false;
        while ((c = in.read()) >= 0) {
            any = true;
            if (c == '\n') break;
            if (c == '\r') continue;
            if (bo.size() < max) bo.write(c);
        }
        if (!any && bo.size() == 0) return null;
        return new String(bo.toByteArray(), "ISO-8859-1");
    }

    private static byte[] bytes(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (Exception ignore) {
        }
    }

    private static void closeQuietly(ServerSocket s) {
        if (s == null) return;
        try {
            s.close();
        } catch (Exception ignore) {
        }
    }

    private void log(String msg) {
        Listener l = listener;
        if (l != null) {
            try {
                l.onLog(msg);
            } catch (Exception ignore) {
            }
        }
    }

    // ==================================================================
    // 三、局域网 IP 探测
    // ==================================================================

    /**
     * 遍历网卡找 IPv4 私网地址，优先 wlan/ap → 192.168 → 10 → 172.16-31。
     * 跳过回环、169.254 链路本地、docker/veth 等虚拟网卡。
     */
    public static String lanIp() {
        String best = null;
        int bestScore = -1;
        String fallback = null;

        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis == null) return "127.0.0.1";
            while (nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                try {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                } catch (Exception e) {
                    continue;
                }
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                int nameScore = 0;
                if (name.startsWith("wlan") || name.startsWith("ap") || name.contains("wifi")) {
                    nameScore = 6;
                } else if (name.startsWith("eth") || name.startsWith("en")) {
                    nameScore = 4;
                } else if (name.startsWith("rmnet") || name.startsWith("ccmni")
                        || name.startsWith("tun") || name.startsWith("ppp")) {
                    nameScore = -5;   // 蜂窝 / VPN，手机热点访问不到
                } else if (name.startsWith("docker") || name.startsWith("veth")
                        || name.startsWith("br-") || name.startsWith("virbr")
                        || name.startsWith("vmnet") || name.startsWith("vbox")) {
                    nameScore = -8;
                }

                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address)) continue;
                    if (a.isLoopbackAddress() || a.isLinkLocalAddress()) continue;
                    String ip = a.getHostAddress();
                    if (ip == null) continue;
                    int dot = ip.indexOf('%');
                    if (dot > 0) ip = ip.substring(0, dot);

                    int base = privateScore(ip);
                    if (fallback == null && nameScore >= 0) fallback = ip;
                    if (base == 0) continue;              // 公网地址不优先
                    int score = base + nameScore;
                    if (score > bestScore) {
                        bestScore = score;
                        best = ip;
                    }
                }
            }
        } catch (Exception ignore) {
        }
        if (best != null) return best;
        if (fallback != null) return fallback;
        return "127.0.0.1";
    }

    private static int privateScore(String ip) {
        if (ip.startsWith("192.168.")) return 30;
        if (ip.startsWith("10.")) return 20;
        if (ip.startsWith("172.")) {
            int p = ip.indexOf('.', 4);
            if (p > 0) {
                try {
                    int second = Integer.parseInt(ip.substring(4, p));
                    if (second >= 16 && second <= 31) return 15;
                } catch (NumberFormatException ignore) {
                }
            }
        }
        if (ip.startsWith("169.254.")) return 0;
        return 0;
    }

    // ==================================================================
    // 四、网页
    // ==================================================================

    private String html() {
        String url = getBaseUrl();
        int n = size();
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">");
        sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">");
        sb.append("<title>题目导出 · ").append(escapeHtml(url)).append("</title><style>");
        sb.append("*{box-sizing:border-box}body{margin:0;font:15px/1.6 -apple-system,BlinkMacSystemFont,'Segoe UI','PingFang SC','Microsoft YaHei',sans-serif;");
        sb.append("background:#0f1115;color:#e8eaed;padding:24px 16px}");
        sb.append(".wrap{max-width:860px;margin:0 auto}");
        sb.append("h1{font-size:20px;margin:0 0 4px;font-weight:600}");
        sb.append(".sub{color:#8b93a1;font-size:13px;margin-bottom:20px}");
        sb.append(".card{background:#171a21;border:1px solid #232833;border-radius:12px;padding:18px;margin-bottom:14px}");
        sb.append(".num{font-size:44px;font-weight:700;letter-spacing:-1px;line-height:1.1}");
        sb.append(".num small{font-size:15px;font-weight:400;color:#8b93a1;margin-left:6px}");
        sb.append(".btns{display:flex;gap:10px;flex-wrap:wrap;margin-top:16px}");
        sb.append("a.btn,button{display:inline-block;padding:11px 18px;border-radius:9px;border:0;font-size:14px;");
        sb.append("font-weight:600;text-decoration:none;cursor:pointer;transition:.15s}");
        sb.append(".primary{background:#3b82f6;color:#fff}.primary:hover{background:#2f6fdc}");
        sb.append(".ghost{background:#232833;color:#e8eaed}.ghost:hover{background:#2c3340}");
        sb.append("code{background:#0c0e12;border:1px solid #232833;border-radius:6px;padding:2px 7px;font-size:13px;color:#7dd3fc}");
        sb.append("table{width:100%;border-collapse:collapse;font-size:13px;margin-top:6px}");
        sb.append("th,td{text-align:left;padding:8px 10px;border-bottom:1px solid #232833;vertical-align:top}");
        sb.append("th{color:#8b93a1;font-weight:500;font-size:12px}");
        sb.append("td.q{max-width:520px}");
        sb.append(".tag{display:inline-block;font-size:11px;padding:1px 7px;border-radius:20px;background:#1e3a5f;color:#93c5fd}");
        sb.append(".ok{color:#4ade80}.bad{color:#f87171}");
        sb.append("</style></head><body><div class=\"wrap\">");

        sb.append("<h1>题目导出</h1>");
        sb.append("<div class=\"sub\">电脑和手机连同一个 WiFi，浏览器打开这个地址即可。</div>");

        sb.append("<div class=\"card\"><div class=\"num\" id=\"cnt\">").append(n)
          .append("<small>道题</small></div>");
        sb.append("<div class=\"sub\" style=\"margin:10px 0 0\">服务地址 <code>")
          .append(escapeHtml(url)).append("</code>");
        sb.append(" · <span id=\"live\" class=\"ok\">● 已连接</span></div>");
        sb.append("<div class=\"btns\">");
        sb.append("<a class=\"btn primary\" href=\"/api/questions?download=1\" download=\"questions.json\">下载 JSON</a>");
        sb.append("<button class=\"btn ghost\" id=\"copy\">复制 JSON 到剪贴板</button>");
        sb.append("<button class=\"btn ghost\" id=\"refresh\">刷新</button>");
        sb.append("</div></div>");

        sb.append("<div class=\"card\"><div class=\"sub\" style=\"margin:0 0 8px\">最新抓到的题（前 30 条）</div>");
        sb.append("<table><thead><tr><th>#</th><th>题干</th><th>答案</th></tr></thead>");
        sb.append("<tbody id=\"rows\"><tr><td colspan=\"3\" class=\"sub\">加载中…</td></tr></tbody></table></div>");

        sb.append("<div class=\"card\"><div class=\"sub\" style=\"margin:0\">命令行拉取：<br>")
          .append("<code>python receive_questions.py --url ").append(escapeHtml(trimSlash(url)))
          .append("</code></div></div>");

        sb.append("</div><script>");
        sb.append("function esc(s){var d=document.createElement('div');d.textContent=s==null?'':s;return d.innerHTML}");
        sb.append("function load(){fetch('/api/questions',{cache:'no-store'}).then(function(r){return r.json()})");
        sb.append(".then(function(d){");
        sb.append("document.getElementById('cnt').innerHTML=d.count+'<small>道题</small>';");
        sb.append("var tb=document.getElementById('rows');tb.innerHTML='';");
        sb.append("if(!d.items.length){tb.innerHTML='<tr><td colspan=3 class=sub>还没有抓到题，先在手机上开始答题。</td></tr>';return}");
        sb.append("d.items.slice(0,30).forEach(function(it,i){");
        sb.append("var tr=document.createElement('tr');");
        sb.append("tr.innerHTML='<td>'+(i+1)+'</td><td class=q>'+esc(it.q)+'</td><td><span class=tag>'+esc(it.ans||'-')+'</span></td>';");
        sb.append("tb.appendChild(tr)});");
        sb.append("document.getElementById('live').className='ok';document.getElementById('live').textContent='● 已连接';");
        sb.append("}).catch(function(){var l=document.getElementById('live');l.className='bad';l.textContent='● 手机端已断开'})}");
        sb.append("document.getElementById('refresh').onclick=load;");
        sb.append("document.getElementById('copy').onclick=function(){");
        sb.append("fetch('/api/questions',{cache:'no-store'}).then(function(r){return r.text()}).then(function(t){");
        sb.append("if(navigator.clipboard&&navigator.clipboard.writeText){navigator.clipboard.writeText(t).then(function(){alert('已复制 '+t.length+' 字符')})}");
        sb.append("else{var ta=document.createElement('textarea');ta.value=t;document.body.appendChild(ta);ta.select();document.execCommand('copy');ta.remove();alert('已复制')}})};");
        sb.append("load();setInterval(load,3000);");
        sb.append("</script></body></html>");
        return sb.toString();
    }

    private static String trimSlash(String u) {
        if (u == null) return "";
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    private static String escapeHtml(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                case '\'': sb.append("&#39;"); break;
                default: sb.append(c);
            }
        }
        return sb.toString();
    }

    /** 调试用：把当前题库打成 JSON 字符串（等价于 /api/questions 的 body）。 */
    public static String dump() {
        return toJson();
    }
}