package com.zansh.webgal.data;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import com.zansh.webgal.model.Game;
import com.zansh.webgal.model.Pack;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 汉化包仓库。
 *
 * - 导入时把 MTool 的翻译 json 规范化为 JSONL（每行 ["src","dst",flags]），
 *   flags: bit0 = regex, bit1 = 大小写不敏感（即 case_sensitive=false）。
 * - 每个游戏一份独立字典：filesDir/tr/<gameId>/ 下各自存放 index.json、pack.jsonl、combined.json。
 * - 支持多份叠加：按导入顺序合并，后面的覆盖前面的。
 * - 只生成播放时下发给 WebView 的字典，不会触碰游戏原始文件。
 */
public class PackStore {

    private static final String TAG = "PackStore";
    private static final String PREFS = "webgal_tr";
    private static final String KEY_MASTER = "master_enabled";

    private static PackStore sInstance;

    public static synchronized PackStore get(Context ctx) {
        if (sInstance == null) sInstance = new PackStore(ctx.getApplicationContext());
        return sInstance;
    }

    private final Context ctx;
    private final File dir;
    private final SharedPreferences prefs;
    private final AtomicLong revision = new AtomicLong(1);
    /** gameId -> 该游戏的翻译包列表（懒加载） */
    private final Map<String, List<Pack>> gamePacks = new HashMap<>();
    /** gameId -> 上次生成 combined.json 时的 revision */
    private final Map<String, Long> combinedRevs = new HashMap<>();

    private PackStore(Context ctx) {
        this.ctx = ctx;
        dir = new File(ctx.getFilesDir(), "tr");
        if (!dir.exists()) dir.mkdirs();
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        migrateLegacy();
    }

    // ---------------------------------------------------------------- 元数据

    /** 只保留文件系统安全字符，gameId 本应是 UUID */
    private static String safeGameId(String gameId) {
        if (gameId == null || gameId.trim().isEmpty()) return "_unknown";
        StringBuilder sb = new StringBuilder(gameId.length());
        for (int i = 0; i < gameId.length(); i++) {
            char c = gameId.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }

    private File gameDir(String gid) {
        File d = new File(dir, gid);
        if (!d.exists()) //noinspection ResultOfMethodCallIgnored
            d.mkdirs();
        return d;
    }

    private File indexFile(String gid) {
        return new File(gameDir(gid), "index.json");
    }

    private File packFile(String gid, String id) {
        return new File(gameDir(gid), id + ".jsonl");
    }

    private File combinedFile(String gid) {
        return new File(gameDir(gid), "combined.json");
    }

    private List<Pack> packsFor(String gameId) {
        String gid = safeGameId(gameId);
        List<Pack> list = gamePacks.get(gid);
        if (list == null) {
            list = new ArrayList<>();
            readIndex(gid, list);
            gamePacks.put(gid, list);
        }
        return list;
    }

    private void readIndex(String gid, List<Pack> out) {
        File f = indexFile(gid);
        if (!f.exists()) return;
        try {
            RandomAccessFile raf = new RandomAccessFile(f, "r");
            byte[] data = new byte[(int) raf.length()];
            raf.readFully(data);
            raf.close();
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Pack p = Pack.fromJson(o);
                p.gameId = gid;
                if (!packFile(gid, p.id).exists()) continue;
                out.add(p);
            }
        } catch (Exception e) {
            Log.e(TAG, "load index failed: " + gid, e);
        }
    }

    private void writeIndex(String gid, List<Pack> list) {
        JSONArray arr = new JSONArray();
        for (Pack p : list) {
            try {
                arr.put(p.toJson());
            } catch (Exception ignored) {
            }
        }
        File target = indexFile(gid);
        File tmp = new File(target.getParentFile(), "index.json.tmp");
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
            if (!tmp.renameTo(target)) {
                FileOutputStream direct = new FileOutputStream(target);
                direct.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                direct.close();
                tmp.delete();
            }
        } catch (IOException e) {
            Log.e(TAG, "save index failed: " + gid, e);
        }
    }

    private synchronized void saveIndex(String gameId) {
        String gid = safeGameId(gameId);
        writeIndex(gid, packsFor(gid));
    }

    /** 旧版是全局共用字典（tr/index.json），升级时归到最近玩过的游戏，避免丢失。 */
    private synchronized void migrateLegacy() {
        File oldIndex = new File(dir, "index.json");
        if (!oldIndex.exists()) return;
        List<Game> games = GameStore.get(ctx).list();
        if (games.isEmpty()) return;

        Game target = null;
        for (Game g : games) {
            if (target == null
                    || g.lastPlayed > target.lastPlayed
                    || (g.lastPlayed == target.lastPlayed && g.addedAt > target.addedAt)) {
                target = g;
            }
        }
        String gid = safeGameId(target.id);
        List<Pack> list = new ArrayList<>();
        readIndex(gid, list);
        try {
            RandomAccessFile raf = new RandomAccessFile(oldIndex, "r");
            byte[] data = new byte[(int) raf.length()];
            raf.readFully(data);
            raf.close();
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Pack p = Pack.fromJson(o);
                p.gameId = gid;
                File dst = packFile(gid, p.id);
                File src = new File(dir, p.id + ".jsonl");
                if (!dst.exists()) {
                    if (!src.exists()) continue;
                    if (!src.renameTo(dst)) {
                        try {
                            copyFile(src, dst);
                        } catch (IOException e) {
                            Log.e(TAG, "migrate pack failed: " + p.id, e);
                            continue;
                        }
                    }
                }
                if (src.exists()) //noinspection ResultOfMethodCallIgnored
                    src.delete();
                boolean dup = false;
                for (Pack q : list) {
                    if (q.id.equals(p.id)) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) list.add(p);
            }
            writeIndex(gid, list);
            //noinspection ResultOfMethodCallIgnored
            oldIndex.delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, "combined.json").delete();
            //noinspection ResultOfMethodCallIgnored
            new File(dir, "combined.json.tmp").delete();
            Log.i(TAG, "旧版字典已迁移到游戏 " + target.name);
        } catch (Exception e) {
            Log.e(TAG, "migrate legacy index failed", e);
        }
    }

    public synchronized List<Pack> list(String gameId) {
        return new ArrayList<>(packsFor(gameId));
    }

    public synchronized int enabledCount(String gameId) {
        if (!isMasterEnabled()) return 0;
        int n = 0;
        for (Pack p : packsFor(gameId)) if (p.enabled) n++;
        return n;
    }

    public boolean isMasterEnabled() {
        return prefs.getBoolean(KEY_MASTER, true);
    }

    public void setMasterEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_MASTER, v).apply();
        bump();
    }

    public synchronized void setEnabled(String gameId, String id, boolean enabled) {
        for (Pack p : packsFor(gameId)) {
            if (p.id.equals(id)) {
                p.enabled = enabled;
                saveIndex(gameId);
                bump();
                return;
            }
        }
    }

    public synchronized void delete(String gameId, String id) {
        List<Pack> list = packsFor(gameId);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id.equals(id)) {
                list.remove(i);
                //noinspection ResultOfMethodCallIgnored
                packFile(safeGameId(gameId), id).delete();
                saveIndex(gameId);
                bump();
                return;
            }
        }
    }

    public synchronized void rename(String gameId, String id, String name) {
        for (Pack p : packsFor(gameId)) {
            if (p.id.equals(id)) {
                p.name = name;
                saveIndex(gameId);
                bump();
                return;
            }
        }
    }

    public long revision() {
        return revision.get();
    }

    private void bump() {
        revision.incrementAndGet();
    }

    // ---------------------------------------------------------------- 导入

    /**
     * 解析翻译 json 并归一化为 src/dst 条目。支持：
     * 数组条目、任意层包装数组、{"原文":"译文"} 字典、字段别名；
     * 容忍 UTF-8 BOM、UTF-16、首尾空白。阻塞调用，请在后台线程执行。
     */
    public Pack importPack(String gameId, ContentResolver cr, Uri uri, String displayName) throws IOException {
        String gid = safeGameId(gameId);
        String id = UUID.randomUUID().toString();
        File tmp = new File(gameDir(gid), id + ".jsonl.tmp");
        File target = packFile(gid, id);
        int count;
        long bytes;

        InputStream raw = cr.openInputStream(uri);
        if (raw == null) throw new IOException("无法读取所选文件");
        try {
            String text = readText(new BufferedInputStream(raw, 256 * 1024));

            FileOutputStream fos = new FileOutputStream(tmp);
            Writer w = new OutputStreamWriter(new BufferedOutputStream(fos, 256 * 1024), StandardCharsets.UTF_8);
            try {
                count = normalizeAndWrite(text, w);
                w.flush();
            } finally {
                try {
                    w.close();
                } catch (IOException ignored) {
                }
            }
            bytes = tmp.length();
            if (!tmp.renameTo(target)) {
                throw new IOException("保存翻译包失败");
            }
        } finally {
            try {
                raw.close();
            } catch (IOException ignored) {
            }
            if (tmp.exists()) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }

        Pack p = new Pack();
        p.id = id;
        p.gameId = gid;
        p.name = cleanName(displayName);
        p.count = count;
        p.bytes = bytes;
        p.enabled = true;
        p.importedAt = System.currentTimeMillis();

        synchronized (this) {
            packsFor(gid).add(p);
            saveIndex(gid);
            bump();
        }
        return p;
    }

    private static String cleanName(String displayName) {
        if (displayName == null || displayName.trim().isEmpty()) return "未命名翻译";
        String n = displayName.trim();
        String lower = n.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".json")) n = n.substring(0, n.length() - 5);
        else if (lower.endsWith(".txt")) n = n.substring(0, n.length() - 4);
        return n;
    }

    private static final String[] SRC_KEYS = {"src", "original", "text", "ja", "source"};
    private static final String[] DST_KEYS = {"dst", "translated", "zh", "target"};

    /**
     * 把多种翻译文件结构归一化为统一的 src/dst 条目：
     * 1) [{src,dst}]；2) {data:[...]} / {translations:[...]} 等任意包装数组；
     * 3) {"原文":"译文"} 键值字典；4) 字段别名 original/text/ja/source、translated/zh/target。
     */
    private int normalizeAndWrite(String text, Writer out) throws IOException {
        if (text.isEmpty()) throw new IOException("文件是空的");

        Object root;
        char first = text.charAt(0);
        try {
            if (first == '[') {
                root = new JSONArray(text);
            } else if (first == '{') {
                root = new JSONObject(text);
            } else {
                throw new JSONException("开头不是 { 或 [");
            }
        } catch (JSONException e) {
            String detail = e.getMessage();
            if (detail == null || detail.trim().isEmpty()) detail = "无法解析";
            throw new IOException("json 解析失败：" + detail.trim());
        }

        int count = collect(root, out, true);
        if (count == 0) {
            throw new IOException("未识别的翻译格式（读到的是 " + describe(root) + "）");
        }
        return count;
    }

    private int collect(Object node, Writer out, boolean root) throws IOException {
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            int count = 0;
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item instanceof JSONObject) {
                    int r = writeObjectEntry((JSONObject) item, out);
                    count += r >= 0 ? r : collect(item, out, false);
                } else if (item instanceof JSONArray) {
                    count += collect(item, out, false);
                }
            }
            return count;
        }

        if (node instanceof JSONObject) {
            JSONObject obj = (JSONObject) node;
            int r = writeObjectEntry(obj, out);
            if (r >= 0) return r;

            boolean hasContainer = false;
            Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                Object v = obj.opt(it.next());
                if (v instanceof JSONArray || v instanceof JSONObject) {
                    hasContainer = true;
                    break;
                }
            }

            // 字典形态只认顶层：{"原文":"译文"}
            if (root && !hasContainer) {
                return writeDict(obj, out);
            }

            int count = 0;
            it = obj.keys();
            while (it.hasNext()) {
                Object v = obj.opt(it.next());
                if (v instanceof JSONArray || v instanceof JSONObject) {
                    count += collect(v, out, false);
                }
            }
            return count;
        }

        return 0;
    }

    /** @return -1 不是条目结构；0 是条目但被跳过（空值/相同/超长）；1 已写入 */
    private int writeObjectEntry(JSONObject obj, Writer out) throws IOException {
        String src = firstScalar(obj, SRC_KEYS);
        String dst = firstScalar(obj, DST_KEYS);
        if (src == null || dst == null) return -1;

        boolean regex = truthy(obj.opt("regex"));
        boolean caseSensitive = !obj.has("case_sensitive") || truthy(obj.opt("case_sensitive"));
        return writeEntry(src, dst, regex, caseSensitive, out) ? 1 : 0;
    }

    private int writeDict(JSONObject obj, Writer out) throws IOException {
        int count = 0;
        Iterator<String> it = obj.keys();
        while (it.hasNext()) {
            String src = it.next();
            String dst = scalarToString(obj.opt(src));
            if (dst == null) continue;
            if (writeEntry(src, dst, false, true, out)) count++;
        }
        return count;
    }

    private static String firstScalar(JSONObject obj, String[] keys) {
        for (String k : keys) {
            if (!obj.has(k)) continue;
            String v = scalarToString(obj.opt(k));
            if (v != null) return v;
        }
        return null;
    }

    private static String scalarToString(Object v) {
        if (v == null || v == JSONObject.NULL) return null;
        if (v instanceof String) return (String) v;
        if (v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return null;
    }

    private static boolean truthy(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        if (v instanceof String) {
            String s = ((String) v).trim();
            return "true".equalsIgnoreCase(s) || "1".equals(s) || "yes".equalsIgnoreCase(s);
        }
        return false;
    }

    /** 读取全部字节，跳过 UTF-8 BOM，识别 UTF-16（含无 BOM 的猜测），并去掉首尾空白。 */
    private static String readText(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(256 * 1024);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);

        byte[] data = bos.toByteArray();
        int off = 0;
        Charset charset = StandardCharsets.UTF_8;

        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF) {
            off = 3;
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            off = 2;
            charset = StandardCharsets.UTF_16LE;
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            off = 2;
            charset = StandardCharsets.UTF_16BE;
        } else {
            // 无 BOM 的 UTF-16：看奇偶字节的 0x00 密度
            int half = Math.min(data.length, 4096) / 2;
            if (half > 0) {
                int evenZeros = zeroCount(data, 0);
                int oddZeros = zeroCount(data, 1);
                if (oddZeros > half / 3 && evenZeros < half / 10) {
                    charset = StandardCharsets.UTF_16LE;
                } else if (evenZeros > half / 3 && oddZeros < half / 10) {
                    charset = StandardCharsets.UTF_16BE;
                }
            }
        }

        String s = new String(data, off, data.length - off, charset);
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') s = s.substring(1);
        return s.trim();
    }

    private static int zeroCount(byte[] data, int parity) {
        int lim = Math.min(data.length, 4096);
        int zeros = 0;
        for (int i = parity; i < lim; i += 2) {
            if (data[i] == 0) zeros++;
        }
        return zeros;
    }

    private static String describe(Object root) {
        if (root instanceof JSONArray) {
            JSONArray arr = (JSONArray) root;
            StringBuilder sb = new StringBuilder("数组，共 ").append(arr.length()).append(" 项");
            if (arr.length() > 0) {
                Object first = arr.opt(0);
                sb.append("，首项是").append(typeName(first));
                if (first instanceof JSONObject) {
                    sb.append("，键：").append(keysPreview((JSONObject) first));
                }
            }
            return sb.toString();
        }
        if (root instanceof JSONObject) {
            return "对象，键：" + keysPreview((JSONObject) root);
        }
        return typeName(root);
    }

    private static String keysPreview(JSONObject obj) {
        if (obj.length() == 0) return "（空）";
        StringBuilder sb = new StringBuilder();
        Iterator<String> it = obj.keys();
        int n = 0;
        while (it.hasNext() && n < 6) {
            if (n > 0) sb.append("、");
            sb.append(it.next());
            n++;
        }
        if (obj.length() > 6) sb.append("…");
        return sb.toString();
    }

    private static String typeName(Object v) {
        if (v == null || v == JSONObject.NULL) return "空值";
        if (v instanceof JSONObject) return "对象";
        if (v instanceof JSONArray) return "数组";
        if (v instanceof String) return "字符串";
        if (v instanceof Number) return "数字";
        if (v instanceof Boolean) return "布尔值";
        return v.getClass().getSimpleName();
    }

    private boolean writeEntry(String src, String dst, boolean regex, boolean caseSensitive, Writer out)
            throws IOException {
        if (src == null || dst == null) return false;
        if (src.isEmpty() || dst.isEmpty()) return false;
        if (src.equals(dst)) return false;
        // 过长的条目通常是误导出，跳过以免拖慢前端匹配
        if (src.length() > 4000) return false;

        int flags = 0;
        if (regex) flags |= 1;
        if (!caseSensitive) flags |= 2;

        StringBuilder sb = new StringBuilder(src.length() + dst.length() + 16);
        sb.append("[\"");
        escape(src, sb);
        sb.append("\",\"");
        escape(dst, sb);
        sb.append("\",").append(flags).append("]\n");
        out.write(sb.toString());
        return true;
    }

    private static void escape(String s, StringBuilder sb) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
    }

    // ---------------------------------------------------------------- 下发字典

    /**
     * 返回合并后的字典文件（JSON 数组）。内容随 revision 变化自动重建。
     */
    public synchronized File getCombinedFile(String gameId) {
        String gid = safeGameId(gameId);
        long rev = revision.get();
        File out = combinedFile(gid);
        Long last = combinedRevs.get(gid);
        if (last != null && last.longValue() == rev && out.exists()) return out;

        File tmp = new File(gameDir(gid), "combined.json.tmp");
        FileOutputStream fos = null;
        Writer w = null;
        try {
            fos = new FileOutputStream(tmp);
            w = new OutputStreamWriter(new BufferedOutputStream(fos, 512 * 1024), StandardCharsets.UTF_8);
            w.write('[');
            boolean first = true;
            if (isMasterEnabled()) {
                for (Pack p : packsFor(gid)) {
                    if (!p.enabled) continue;
                    if (!writePack(gid, p, w, first)) continue;
                    first = false;
                }
            }
            w.write(']');
            w.flush();
            w.close();
            w = null;
            if (!tmp.renameTo(out)) {
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                if (!tmp.renameTo(out)) {
                    // 仍然失败：退化为直接覆盖写
                    copyFile(tmp, out);
                    tmp.delete();
                }
            }
            combinedRevs.put(gid, rev);
        } catch (IOException e) {
            Log.e(TAG, "build combined dict failed: " + gid, e);
        } finally {
            if (w != null) {
                try {
                    w.close();
                } catch (IOException ignored) {
                }
            }
        }
        return out;
    }

    /** @return 合法 json 只允许一个首元素，若本包没有写入任何条目返回 false */
    private boolean writePack(String gid, Pack p, Writer w, boolean first) throws IOException {
        File f = packFile(gid, p.id);
        if (!f.exists()) return false;
        BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8), 128 * 1024);
        boolean wrote = false;
        try {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty()) continue;
                if (!first || wrote) w.write(',');
                w.write(line);
                wrote = true;
            }
        } finally {
            try {
                r.close();
            } catch (IOException ignored) {
            }
        }
        return wrote;
    }

    private static void copyFile(File from, File to) throws IOException {
        FileInputStream in = new FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        byte[] buf = new byte[64 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        out.close();
    }
}
