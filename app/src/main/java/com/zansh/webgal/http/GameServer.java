package com.zansh.webgal.http;

import android.content.res.AssetManager;
import android.util.Log;

import com.zansh.webgal.data.DiagLog;
import com.zansh.webgal.data.PackStore;
import com.zansh.webgal.data.StateStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 极简本地 HTTP 服务：把游戏目录当作网站根目录，以 127.0.0.1 提供访问。
 *
 * 特性：
 *  - 正确的 MIME、Range/206（音视频可拖动）、稳定 origin（localStorage 存档）；
 *  - HTML 在 <head> 后注入汉化脚本，游戏文件本身不改；
 *  - /__tr/state 提供存档镜像读写（跨内核、跨覆盖安装）。
 */
public class GameServer {

    private static final String TAG = "GameServer";
    private static final String INJECT_TAG = "<script src=\"/__tr/inject.js\"></script>";
    /** TyranoScript Config.tjs 的存档方式行：;configSave = file; -> webstorage_compress */
    private static final Pattern TYRANO_CONFIG_SAVE_RE = Pattern.compile(
            "(?m)^(\\s*;\\s*configSave\\s*=\\s*)(?:\"file\"|'file'|file)(\\s*;?[^\\r\\n]*)$");
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_HTML_INJECT = 8 * 1024 * 1024;
    private static final byte[] CRLF = {'\r', '\n'};
    private static final byte[] EMPTY_STATE =
            "{\"t\":0,\"ls\":{}}".getBytes(StandardCharsets.UTF_8);

    private final File root;
    private final PackStore packs;
    private final AssetManager assets;
    private final StateStore states;
    private final String gameId;
    /** 可选：TyranoScript 桌面版（Electron 结构）兼容垫片，默认关闭 */
    private final boolean tyranoCompat;
    private final DiagLog diag;
    private volatile boolean configRewriteLogged;
    /** 每次启动随机生成；入口 URL 带 ?__wgb=<token>，通过后写入 HttpOnly Cookie */
    private final String sessionToken = randomToken();

    private ServerSocket serverSocket;
    private ExecutorService pool;
    private volatile boolean running;
    private Thread acceptThread;
    private int port;
    private volatile byte[] injectJs;
    private volatile byte[] selftestHtml;
    private volatile byte[] selftestBin;

    public GameServer(File root, PackStore packs, AssetManager assets, StateStore states, String gameId,
                      boolean tyranoCompat, DiagLog diag) {
        this.root = root;
        this.packs = packs;
        this.assets = assets;
        this.states = states;
        this.gameId = gameId;
        this.tyranoCompat = tyranoCompat;
        this.diag = diag;
    }

    public int port() {
        return port;
    }

    /** 入口 URL 用，防止本机其他 App / 网页直连本地服务 */
    public String token() {
        return sessionToken;
    }

    public boolean isRunning() {
        return running;
    }

    public void start(int desiredPort) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        try {
            ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), desiredPort), 32);
        } catch (IOException e) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
        ss.setSoTimeout(0);
        serverSocket = ss;
        port = ss.getLocalPort();
        running = true;
        // WebView/Gecko 会保持多条 keep-alive 连接；线程太少会把后续请求堵在队列里。
        // 这里给到 32 个并发线程、不入队，超出直接拒绝，既够用又有上限。
        pool = new ThreadPoolExecutor(32, 32, 0L, TimeUnit.SECONDS,
                new java.util.concurrent.SynchronousQueue<Runnable>(),
                new ThreadPoolExecutor.AbortPolicy());
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "game-server-accept");
        acceptThread.start();
        if (diag != null) {
            diag.add("本地服务", "已启动 127.0.0.1:" + port + " · 兼容模式=" + (tyranoCompat ? "开" : "关"));
        }
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket socket = serverSocket.accept();
                if (!running) {
                    closeQuietly(socket);
                    break;
                }
                try {
                    pool.execute(new Runnable() {
                        @Override
                        public void run() {
                            handleSocket(socket);
                        }
                    });
                } catch (RejectedExecutionException e) {
                    // 连接数过多：直接拒绝，避免线程/内存被耗尽
                    closeQuietly(socket);
                }
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept failed", e);
                break;
            }
        }
    }

    public void stop() {
        running = false;
        try {
            if (serverSocket != null) serverSocket.close();
        } catch (IOException ignored) {
        }
        if (pool != null) pool.shutdownNow();
    }

    // ------------------------------------------------------------------ 连接处理

    private void handleSocket(Socket socket) {
        BufferedInputStream in = null;
        BufferedOutputStream out = null;
        try {
            socket.setSoTimeout(15000);
            socket.setTcpNoDelay(true);
            in = new BufferedInputStream(socket.getInputStream(), 32 * 1024);
            out = new BufferedOutputStream(socket.getOutputStream(), 64 * 1024);

            int served = 0;
            while (running && served < 500) {
                String requestLine = readLine(in, MAX_HEADER_BYTES);
                if (requestLine == null || requestLine.isEmpty()) break;
                String[] parts = requestLine.split(" ");
                if (parts.length < 2) {
                    writeSimple(out, 400, "text/plain; charset=utf-8", "Bad Request", false);
                    break;
                }
                String method = parts[0].toUpperCase(Locale.ROOT);
                String target = parts[1];

                Map<String, String> headers = new HashMap<>();
                String line;
                int headerBytes = 0;
                while ((line = readLine(in, MAX_HEADER_BYTES)) != null && !line.isEmpty()) {
                    headerBytes += line.length();
                    if (headerBytes > MAX_HEADER_BYTES) break;
                    int idx = line.indexOf(':');
                    if (idx > 0) {
                        headers.put(line.substring(0, idx).trim().toLowerCase(Locale.ROOT),
                                line.substring(idx + 1).trim());
                    }
                }

                boolean keepAlive = isKeepAlive(headers);
                byte[] body = null;
                if ("POST".equals(method)) {
                    long len = parseLong(headers.get("content-length"), -1);
                    if (len < 0 || len > StateStore.MAX_BYTES) {
                        writeSimple(out, 413, "text/plain; charset=utf-8", "Payload Too Large", false);
                        break;
                    }
                    body = readN(in, (int) len);
                }

                served++;
                boolean keep = handleRequest(method, target, headers, body, out, keepAlive);
                out.flush();
                if (!keep) break;
            }
        } catch (Exception e) {
            Log.d(TAG, "connection closed: " + e);
        } finally {
            if (out != null) {
                try {
                    out.flush();
                } catch (IOException ignored) {
                }
            }
            closeQuietly(socket);
        }
    }

    private static boolean isKeepAlive(Map<String, String> headers) {
        String conn = headers.get("connection");
        if (conn != null && conn.toLowerCase(Locale.ROOT).contains("close")) return false;
        return true;
    }

    private boolean handleRequest(String method, String target, Map<String, String> headers,
                                  byte[] body, OutputStream out, boolean keepAlive) throws IOException {
        // 本地服务鉴权：只接受 127.0.0.1:<port> 的 Host，且必须带会话 Cookie 或入口 URL 里的 token。
        // 这样本机其他 App、任意网页（含 DNS rebinding）都无法读取游戏文件/存档或写入状态。
        if (!authorized(target, headers)) {
            writeSimple(out, 403, "text/plain; charset=utf-8", "Forbidden", false);
            return false;
        }
        if ("POST".equals(method)) {
            String origin = headers.get("origin");
            if (origin != null && !"null".equalsIgnoreCase(origin) && !isLocalOrigin(origin)) {
                writeSimple(out, 403, "text/plain; charset=utf-8", "Forbidden", false);
                return false;
            }
        }

        String rawPath = target;
        int q = rawPath.indexOf('?');
        if (q >= 0) rawPath = rawPath.substring(0, q);

        if ("OPTIONS".equals(method)) {
            writeSimple(out, 204, "text/plain; charset=utf-8", "", keepAlive);
            return keepAlive;
        }
        if (!"GET".equals(method) && !"HEAD".equals(method) && !"POST".equals(method)) {
            writeSimple(out, 405, "text/plain; charset=utf-8", "Method Not Allowed", false);
            return false;
        }

        String path;
        try {
            path = percentDecode(rawPath);
        } catch (IllegalArgumentException e) {
            writeSimple(out, 400, "text/plain; charset=utf-8", "Bad Request", keepAlive);
            return keepAlive;
        }

        if (path.startsWith("/__tr/")) {
            return serveInternal(path, method, headers, body, out, keepAlive);
        }
        if ("POST".equals(method)) {
            writeSimple(out, 405, "text/plain; charset=utf-8", "Method Not Allowed", false);
            return false;
        }

        File node = resolve(path);
        if (node != null && node.isDirectory()) {
            File index = new File(node, "index.html");
            if (!index.isFile()) index = new File(node, "index.htm");
            if (!index.isFile()) {
                writeSimple(out, 404, "text/plain; charset=utf-8",
                        "未找到网页入口文件（目录中缺少 index.html）：/" + path, keepAlive);
                return keepAlive;
            }
            node = index;
        }
        if (node == null || !node.isFile()) {
            writeSimple(out, 404, "text/plain; charset=utf-8", "Not Found: " + path, keepAlive);
            return keepAlive;
        }
        return writeFile(node, method, headers, out, keepAlive);
    }

    private File resolve(String path) {
        if (root == null) return null;
        String norm;
        try {
            norm = normalize(path);
        } catch (IllegalArgumentException e) {
            return null;
        }
        try {
            File f = new File(root, norm);
            String rp = root.getCanonicalPath();
            String cp = f.getCanonicalPath();
            if (!cp.equals(rp) && !cp.startsWith(rp + File.separator)) return null;
            return f;
        } catch (IOException e) {
            return null;
        }
    }

    /** 归一化相对路径；出现 .. 直接拒绝 */
    private static String normalize(String path) {
        StringBuilder sb = new StringBuilder();
        for (String seg : path.split("/")) {
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg) || seg.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("bad path");
            }
            if (sb.length() > 0) sb.append('/');
            sb.append(seg);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ 内部资源

    private boolean serveInternal(String path, String method, Map<String, String> headers,
                                  byte[] body, OutputStream out, boolean keepAlive) throws IOException {
        if (path.equals("/__tr/inject.js")) {
            byte[] js = loadInjectJs();
            writeHead(out, 200, "text/javascript; charset=utf-8", js.length, "no-store", keepAlive,
                    authExtra(headers));
            if ("GET".equals(method)) out.write(js);
            return keepAlive;
        }
        if (path.equals("/__tr/log") && "POST".equals(method)) {
            if (body == null || body.length > 256 * 1024) {
                writeSimple(out, body == null ? 411 : 413, "text/plain; charset=utf-8", "Bad Request", keepAlive);
                return keepAlive;
            }
            if (diag != null) {
                String text = new String(body, StandardCharsets.UTF_8);
                diag.add("页面", text);
            }
            writeSimple(out, 200, "text/plain; charset=utf-8", "ok", keepAlive);
            return keepAlive;
        }
        if (path.equals("/__tr/dict.json") && ("GET".equals(method) || "HEAD".equals(method))) {
            File f = packs.getCombinedFile(gameId);
            long len = f.exists() ? f.length() : 2;
            if (diag != null) {
                diag.add("汉化", "下发字典 combined.json " + len + " 字节");
            }
            writeHead(out, 200, "application/json; charset=utf-8", len, "no-store", keepAlive, null);
            if ("GET".equals(method)) {
                if (f.exists()) {
                    FileInputStream fis = new FileInputStream(f);
                    try {
                        copy(fis, out, -1);
                    } finally {
                        fis.close();
                    }
                } else {
                    out.write("[]".getBytes(StandardCharsets.UTF_8));
                }
            }
            return keepAlive;
        }
        if (path.equals("/__tr/version")) {
            String v = String.valueOf(packs.revision());
            byte[] b = v.getBytes(StandardCharsets.UTF_8);
            writeHead(out, 200, "text/plain; charset=utf-8", b.length, "no-store", keepAlive, null);
            if ("GET".equals(method)) out.write(b);
            return keepAlive;
        }
        if (path.equals("/__tr/state")) {
            return serveState(method, body, out, keepAlive);
        }
        if (path.equals("/__tr/saves")) {
            byte[] json = buildSaveIndex();
            writeHead(out, 200, "application/json; charset=utf-8", json.length, "no-store", keepAlive, null);
            if ("GET".equals(method)) out.write(json);
            return keepAlive;
        }
        if (path.equals("/__tr/selftest") || path.equals("/__tr/selftest.html")) {
            byte[] html = loadSelftestHtml();
            writeHead(out, 200, "text/html; charset=utf-8", html.length, "no-store", keepAlive,
                    joinExtra("Referrer-Policy: no-referrer\r\n", authExtra(headers)));
            if ("GET".equals(method)) out.write(html);
            return keepAlive;
        }
        if (path.equals("/__tr/selftest.bin")) {
            return writeBytesRange(selftestData(), "application/octet-stream",
                    method, headers, out, keepAlive);
        }
        writeSimple(out, 404, "text/plain; charset=utf-8", "Not Found", keepAlive);
        return keepAlive;
    }

    private boolean serveState(String method, byte[] body, OutputStream out, boolean keepAlive) throws IOException {
        if ("POST".equals(method)) {
            if (body == null) {
                writeSimple(out, 411, "application/json; charset=utf-8", "{\"ok\":false}", keepAlive);
                return keepAlive;
            }
            try {
                new JSONObject(new String(body, StandardCharsets.UTF_8));
            } catch (Exception e) {
                writeSimple(out, 400, "application/json; charset=utf-8", "{\"ok\":false}", keepAlive);
                return keepAlive;
            }
            boolean ok = states.write(gameId, body);
            writeSimple(out, ok ? 200 : 500, "application/json; charset=utf-8",
                    ok ? "{\"ok\":true}" : "{\"ok\":false}", keepAlive);
            return keepAlive;
        }
        byte[] data = states.read(gameId);
        if (data == null || data.length == 0) data = EMPTY_STATE;
        writeHead(out, 200, "application/json; charset=utf-8", data.length, "no-store", keepAlive, null);
        if ("GET".equals(method)) out.write(data);
        return keepAlive;
    }

    /**
     * 列出游戏 save/ 下可导入的桌面存档。
     * 桌面版（NW.js）把存档写成文件，网页运行时引擎却不读这个目录，
     * 因此由注入脚本把这些文件搬进引擎真正使用的存储。
     */
    private byte[] buildSaveIndex() {
        String engine = null;
        if (root != null) {
            if (new File(root, "js/rmmz_core.js").isFile()) engine = "mz";
            else if (new File(root, "js/rpg_core.js").isFile()) engine = "mv";
        }

        JSONArray files = new JSONArray();
        StringBuilder fp = new StringBuilder();
        if (engine != null) {
            String ext = "mz".equals(engine) ? ".rmmzsave" : ".rpgsave";
            File dir = new File(root, "save");
            File[] list = dir.listFiles();
            if (list != null) {
                Arrays.sort(list, new Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        return a.getName().compareTo(b.getName());
                    }
                });
                for (File f : list) {
                    if (!f.isFile()) continue;
                    String name = f.getName();
                    if (!name.endsWith(ext)) continue;
                    String slot = name.substring(0, name.length() - ext.length());
                    if (!"global".equals(slot) && !slot.matches("file\\d+")) continue;
                    try {
                        JSONObject o = new JSONObject();
                        o.put("name", name);
                        o.put("size", f.length());
                        o.put("mtime", f.lastModified());
                        files.put(o);
                        fp.append(name).append(':').append(f.length())
                                .append(':').append(f.lastModified()).append(';');
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // MZ 的存档键是 rmmzsave.<gameId>.<slot>，gameId 写在 data/System.json
        String gameId = "mz".equals(engine) ? readSystemGameId() : null;

        JSONObject res = new JSONObject();
        try {
            res.put("engine", engine == null ? JSONObject.NULL : engine);
            res.put("gameId", gameId == null ? JSONObject.NULL : gameId);
            res.put("files", files);
            res.put("fp", fp.toString());
        } catch (Exception ignored) {
        }
        return res.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String readSystemGameId() {
        File f = new File(root, "data/System.json");
        if (!f.isFile() || f.length() <= 0 || f.length() > 16 * 1024 * 1024) return null;
        try {
            String s = new String(readFile(f), StandardCharsets.UTF_8);
            if (!s.isEmpty() && s.charAt(0) == '\uFEFF') s = s.substring(1);
            JSONObject sys = new JSONObject(s);
            JSONObject adv = sys.optJSONObject("advanced");
            if (adv == null) return null;
            String id = adv.optString("gameId", "");
            return id.isEmpty() ? null : id;
        } catch (Exception e) {
            return null;
        }
    }

    private byte[] loadInjectJs() throws IOException {
        byte[] cached = injectJs;
        if (cached != null) return cached;
        cached = readAsset("tr/inject.js");
        injectJs = cached;
        return cached;
    }

    private byte[] loadSelftestHtml() throws IOException {
        byte[] cached = selftestHtml;
        if (cached != null) return cached;
        cached = readAsset("selftest.html");
        selftestHtml = cached;
        return cached;
    }

    private byte[] readAsset(String name) throws IOException {
        InputStream in = assets.open(name);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private byte[] selftestData() {
        byte[] cached = selftestBin;
        if (cached != null) return cached;
        byte[] b = new byte[256 * 1024];
        for (int i = 0; i < b.length; i++) b[i] = (byte) (i * 31 + 7);
        selftestBin = b;
        return b;
    }

    // ------------------------------------------------------------------ 文件响应

    private boolean writeFile(File file, String method, Map<String, String> headers,
                              OutputStream out, boolean keepAlive) throws IOException {
        String contentType = Mime.of(file.getName());
        long total = file.length();
        String cacheControl = (Mime.isHtml(contentType) || Mime.isText(contentType)) ? "no-store" : "no-cache";

        // Tyrano 桌面版兼容：只在响应里把 Config.tjs 的 file 存档改成浏览器可用的 webstorage_compress，
        // 不修改磁盘上的游戏文件
        if (tyranoCompat && isTyranoConfig(file) && total > 0 && total <= MAX_HTML_INJECT) {
            byte[] rewritten = rewriteTyranoConfig(readFile(file));
            if (!configRewriteLogged) {
                configRewriteLogged = true;
                boolean changed = rewritten.length != total;
                if (diag != null) {
                    diag.add("Tyrano", changed
                            ? "Config.tjs 响应已改写：configSave=file -> webstorage_compress（未改磁盘文件）"
                            : "Config.tjs 响应未发现 configSave=file，保持原样");
                }
            }
            writeHead(out, 200, contentType, rewritten.length, "no-store", keepAlive,
                    authExtra(headers));
            if ("GET".equals(method)) out.write(rewritten);
            return keepAlive;
        }

        // HTML 注入：只对完整文档且体积可控的文件做
        if (Mime.isHtml(contentType) && total > 0 && total <= MAX_HTML_INJECT) {
            byte[] raw = readFile(file);
            byte[] injected = injectHtml(raw);
            writeHead(out, 200, contentType, injected.length, "no-store", keepAlive,
                    joinExtra("Referrer-Policy: no-referrer\r\n", authExtra(headers)));
            if ("GET".equals(method)) out.write(injected);
            return keepAlive;
        }

        if (total <= 0) {
            writeHead(out, 200, contentType, 0, cacheControl, keepAlive, null);
            return keepAlive;
        }

        long[] range = parseRange(headers.get("range"), total);
        if (range == RANGE_UNSATISFIABLE) {
            writeHead(out, 416, contentType, 0, cacheControl, keepAlive,
                    "Content-Range: bytes */" + total + "\r\n");
            return keepAlive;
        }
        boolean partial = range != null;
        long start = partial ? range[0] : 0;
        long end = partial ? range[1] : total - 1;
        long length = end - start + 1;
        String extra = joinExtra(
                partial ? "Content-Range: bytes " + start + "-" + end + "/" + total + "\r\n" : null,
                authExtra(headers));

        writeHead(out, partial ? 206 : 200, contentType, length, cacheControl, keepAlive, extra);
        if ("GET".equals(method)) {
            RandomAccessFile raf = new RandomAccessFile(file, "r");
            try {
                raf.seek(start);
                byte[] buf = new byte[64 * 1024];
                long left = length;
                while (left > 0) {
                    int want = (int) Math.min(buf.length, left);
                    int n = raf.read(buf, 0, want);
                    if (n < 0) break;
                    out.write(buf, 0, n);
                    left -= n;
                }
            } finally {
                try {
                    raf.close();
                } catch (IOException ignored) {
                }
            }
        }
        return keepAlive;
    }

    private boolean writeBytesRange(byte[] data, String contentType, String method,
                                    Map<String, String> headers, OutputStream out, boolean keepAlive) throws IOException {
        long total = data.length;
        long[] range = parseRange(headers.get("range"), total);
        if (range == RANGE_UNSATISFIABLE) {
            writeHead(out, 416, contentType, 0, "no-store", keepAlive,
                    "Content-Range: bytes */" + total + "\r\n");
            return keepAlive;
        }
        boolean partial = range != null;
        long start = partial ? range[0] : 0;
        long end = partial ? range[1] : total - 1;
        long length = end - start + 1;
        String extra = partial ? "Content-Range: bytes " + start + "-" + end + "/" + total + "\r\n" : null;
        writeHead(out, partial ? 206 : 200, contentType, length, "no-store", keepAlive, extra);
        if ("GET".equals(method)) out.write(data, (int) start, (int) length);
        return keepAlive;
    }

    private static final long[] RANGE_UNSATISFIABLE = new long[0];

    /** @return null 表示整文件；RANGE_UNSATISFIABLE 表示 416 */
    private static long[] parseRange(String header, long total) {
        if (header == null || total <= 0) return null;
        String h = header.trim();
        if (!h.startsWith("bytes=")) return null;
        h = h.substring(6).trim();
        int comma = h.indexOf(',');
        if (comma >= 0) h = h.substring(0, comma).trim();
        int dash = h.indexOf('-');
        if (dash < 0) return null;
        try {
            String s = h.substring(0, dash).trim();
            String e = h.substring(dash + 1).trim();
            long start;
            long end;
            if (s.isEmpty()) {
                long suffix = Long.parseLong(e);
                if (suffix <= 0) return RANGE_UNSATISFIABLE;
                start = Math.max(0, total - suffix);
                end = total - 1;
            } else {
                start = Long.parseLong(s);
                end = e.isEmpty() ? total - 1 : Long.parseLong(e);
            }
            if (start < 0 || start >= total || end < start) return RANGE_UNSATISFIABLE;
            if (end >= total) end = total - 1;
            return new long[]{start, end};
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static byte[] readFile(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_HTML_INJECT) + 64);
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void copy(InputStream in, OutputStream out, long length) throws IOException {
        byte[] buf = new byte[64 * 1024];
        long left = length;
        while (length < 0 || left > 0) {
            int want = length < 0 ? buf.length : (int) Math.min(buf.length, left);
            int n = in.read(buf, 0, want);
            if (n < 0) break;
            out.write(buf, 0, n);
            if (length >= 0) left -= n;
        }
    }

    private static boolean isTyranoConfig(File file) {
        String p = file.getAbsolutePath().replace('\\', '/').toLowerCase(Locale.ROOT);
        return p.endsWith("/data/system/config.tjs");
    }

    /** 只改响应内容：把 Electron 的 file 存档方式改成浏览器可用的 webstorage_compress */
    private static byte[] rewriteTyranoConfig(byte[] raw) {
        String text = new String(raw, StandardCharsets.UTF_8);
        boolean bom = text.startsWith("\uFEFF");
        if (bom) text = text.substring(1);
        Matcher m = TYRANO_CONFIG_SAVE_RE.matcher(text);
        if (!m.find()) return raw;
        String out = m.replaceAll("$1webstorage_compress$2");
        if (bom) out = "\uFEFF" + out;
        if (out.equals(new String(raw, StandardCharsets.UTF_8))) return raw;
        return out.getBytes(StandardCharsets.UTF_8);
    }

    /** 在 <head> 后插入汉化脚本；缺少 head 时依次回退到 <html> 或文档开头 */
    private static byte[] injectHtml(byte[] html) {
        byte[] tag = INJECT_TAG.getBytes(StandardCharsets.US_ASCII);
        int idx = indexOfIgnoreCase(html, "<head", 0);
        if (idx < 0) idx = indexOfIgnoreCase(html, "<html", 0);
        int insertAt = 0;
        if (idx >= 0) {
            int gt = indexOfByte(html, (byte) '>', idx);
            if (gt >= 0) insertAt = gt + 1;
        }
        byte[] out = new byte[html.length + tag.length];
        System.arraycopy(html, 0, out, 0, insertAt);
        System.arraycopy(tag, 0, out, insertAt, tag.length);
        System.arraycopy(html, insertAt, out, insertAt + tag.length, html.length - insertAt);
        return out;
    }

    private static int indexOfIgnoreCase(byte[] data, String needle, int from) {
        int n = needle.length();
        int limit = data.length - n;
        for (int i = Math.max(0, from); i <= limit; i++) {
            boolean ok = true;
            for (int j = 0; j < n; j++) {
                int a = data[i + j] & 0xFF;
                int b = needle.charAt(j);
                if (a >= 'A' && a <= 'Z') a += 32;
                if (a != b) {
                    ok = false;
                    break;
                }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static int indexOfByte(byte[] data, byte b, int from) {
        for (int i = Math.max(0, from); i < data.length; i++) {
            if (data[i] == b) return i;
        }
        return -1;
    }

    // ------------------------------------------------------------------ 鉴权

    private static String randomToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x));
        return sb.toString();
    }

    private boolean authorized(String target, Map<String, String> headers) {
        String host = headers.get("host");
        if (host == null) return false;
        String h = host.trim().toLowerCase(Locale.ROOT);
        if (!h.equals("127.0.0.1:" + port) && !h.equals("localhost:" + port)) return false;
        if (hasSessionCookie(headers.get("cookie"))) return true;
        String t = queryParam(target, "__wgb");
        return t != null && constantTimeEquals(t, sessionToken);
    }

    private boolean hasSessionCookie(String cookie) {
        if (cookie == null) return false;
        for (String part : cookie.split(";")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            if (!"wgb_session".equals(part.substring(0, eq).trim())) continue;
            return constantTimeEquals(part.substring(eq + 1).trim(), sessionToken);
        }
        return false;
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),
                b.getBytes(StandardCharsets.UTF_8));
    }

    private static String queryParam(String target, String name) {
        int q = target.indexOf('?');
        if (q < 0) return null;
        for (String part : target.substring(q + 1).split("&")) {
            int eq = part.indexOf('=');
            String key = eq < 0 ? part : part.substring(0, eq);
            if (!name.equals(key)) continue;
            try {
                return eq < 0 ? "" : percentDecode(part.substring(eq + 1));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    private boolean isLocalOrigin(String origin) {
        String o = origin.trim().toLowerCase(Locale.ROOT);
        return o.equals("http://127.0.0.1:" + port) || o.equals("http://localhost:" + port);
    }

    /** 首次带 token 访问 HTML 时下发会话 Cookie，之后子资源靠 Cookie 通过鉴权 */
    private String authExtra(Map<String, String> headers) {
        if (hasSessionCookie(headers.get("cookie"))) return null;
        return "Set-Cookie: wgb_session=" + sessionToken
                + "; Path=/; HttpOnly; SameSite=Strict\r\n";
    }

    private static String joinExtra(String a, String b) {
        if (a == null) return b;
        if (b == null) return a;
        return a + b;
    }

    // ------------------------------------------------------------------ 基础工具

    private static void writeSimple(OutputStream out, int code, String contentType, String body, boolean keepAlive) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        writeHead(out, code, contentType, b.length, "no-store", keepAlive, null);
        if (b.length > 0) out.write(b);
    }

    private static void writeHead(OutputStream out, int code, String contentType, long length,
                                  String cacheControl, boolean keepAlive, String extra) throws IOException {
        StringBuilder sb = new StringBuilder(320);
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(length).append("\r\n");
        sb.append("Accept-Ranges: bytes\r\n");
        sb.append("Cache-Control: ").append(cacheControl).append("\r\n");
        if (extra != null) sb.append(extra);
        sb.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String reason(int code) {
        switch (code) {
            case 200:
                return "OK";
            case 204:
                return "No Content";
            case 206:
                return "Partial Content";
            case 400:
                return "Bad Request";
            case 403:
                return "Forbidden";
            case 404:
                return "Not Found";
            case 405:
                return "Method Not Allowed";
            case 411:
                return "Length Required";
            case 413:
                return "Payload Too Large";
            case 416:
                return "Range Not Satisfiable";
            case 500:
                return "Internal Server Error";
            default:
                return "OK";
        }
    }

    private static long parseLong(String s, long def) {
        if (s == null) return def;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static byte[] readN(InputStream in, int len) throws IOException {
        byte[] data = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(data, off, len - off);
            if (n < 0) break;
            off += n;
        }
        if (off == len) return data;
        byte[] shorter = new byte[off];
        System.arraycopy(data, 0, shorter, 0, off);
        return shorter;
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') bos.write(c);
            if (bos.size() > max) break;
        }
        if (c < 0 && bos.size() == 0) return null;
        return bos.toString("ISO-8859-1");
    }

    private static String percentDecode(String s) {
        if (s.indexOf('%') < 0) return s;
        ByteArrayOutputStream bos = new ByteArrayOutputStream(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                int hi = Character.digit(s.charAt(i + 1), 16);
                int lo = Character.digit(s.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) throw new IllegalArgumentException("bad escape");
                bos.write((hi << 4) + lo);
                i += 2;
            } else {
                byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bos.write(b, 0, b.length);
            }
        }
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
        }
    }
}
