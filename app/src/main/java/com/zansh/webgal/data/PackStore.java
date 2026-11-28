package com.zansh.webgal.data;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.JsonReader;
import android.util.JsonToken;
import android.util.Log;

import com.zansh.webgal.model.Pack;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PushbackInputStream;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 汉化包仓库。
 *
 * - 导入时把 MTool 的翻译 json 规范化为 JSONL（每行 ["src","dst",flags]），
 *   flags: bit0 = regex, bit1 = 大小写不敏感（即 case_sensitive=false）。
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
    private final File indexFile;
    private final File combinedFile;
    private final List<Pack> packs = new ArrayList<>();
    private final SharedPreferences prefs;
    private final AtomicLong revision = new AtomicLong(1);

    private long combinedRev = -1;

    private PackStore(Context ctx) {
        this.ctx = ctx;
        dir = new File(ctx.getFilesDir(), "tr");
        if (!dir.exists()) dir.mkdirs();
        indexFile = new File(dir, "index.json");
        combinedFile = new File(dir, "combined.json");
        prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        loadIndex();
    }

    // ---------------------------------------------------------------- 元数据

    private synchronized void loadIndex() {
        packs.clear();
        if (!indexFile.exists()) return;
        try {
            RandomAccessFile raf = new RandomAccessFile(indexFile, "r");
            byte[] data = new byte[(int) raf.length()];
            raf.readFully(data);
            raf.close();
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    Pack p = Pack.fromJson(o);
                    if (!packFile(p.id).exists()) continue;
                    packs.add(p);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "load index failed", e);
        }
    }

    private synchronized void saveIndex() {
        JSONArray arr = new JSONArray();
        for (Pack p : packs) {
            try {
                arr.put(p.toJson());
            } catch (Exception ignored) {
            }
        }
        File tmp = new File(dir, "index.json.tmp");
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            fos.close();
            if (!tmp.renameTo(indexFile)) {
                FileOutputStream direct = new FileOutputStream(indexFile);
                direct.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                direct.close();
                tmp.delete();
            }
        } catch (IOException e) {
            Log.e(TAG, "save index failed", e);
        }
    }

    private File packFile(String id) {
        return new File(dir, id + ".jsonl");
    }

    public synchronized List<Pack> list() {
        return new ArrayList<>(packs);
    }

    public synchronized int enabledCount() {
        if (!isMasterEnabled()) return 0;
        int n = 0;
        for (Pack p : packs) if (p.enabled) n++;
        return n;
    }

    public boolean isMasterEnabled() {
        return prefs.getBoolean(KEY_MASTER, true);
    }

    public void setMasterEnabled(boolean v) {
        prefs.edit().putBoolean(KEY_MASTER, v).apply();
        bump();
    }

    public synchronized void setEnabled(String id, boolean enabled) {
        for (Pack p : packs) {
            if (p.id.equals(id)) {
                p.enabled = enabled;
                saveIndex();
                bump();
                return;
            }
        }
    }

    public synchronized void delete(String id) {
        for (int i = 0; i < packs.size(); i++) {
            if (packs.get(i).id.equals(id)) {
                packs.remove(i);
                //noinspection ResultOfMethodCallIgnored
                packFile(id).delete();
                saveIndex();
                bump();
                return;
            }
        }
    }

    public synchronized void rename(String id, String name) {
        for (Pack p : packs) {
            if (p.id.equals(id)) {
                p.name = name;
                saveIndex();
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
     * 解析 MTool 格式的翻译 json（数组，元素含 src/dst/regex/case_sensitive）。
     * 阻塞调用，请在后台线程执行。
     */
    public Pack importPack(ContentResolver cr, Uri uri, String displayName) throws IOException {
        String id = UUID.randomUUID().toString();
        File tmp = new File(dir, id + ".jsonl.tmp");
        File target = packFile(id);
        int count = 0;
        long bytes = 0;
        Charset charset = StandardCharsets.UTF_8;

        InputStream raw = cr.openInputStream(uri);
        if (raw == null) throw new IOException("无法读取所选文件");
        PushbackInputStream in = new PushbackInputStream(new BufferedInputStream(raw, 256 * 1024), 4);
        try {
            byte[] head = new byte[4];
            int read = in.read(head, 0, 4);
            if (read >= 2 && (head[0] & 0xFF) == 0xFF && (head[1] & 0xFF) == 0xFE) {
                charset = StandardCharsets.UTF_16LE;
                if (read > 2) in.unread(head, 2, read - 2);
            } else if (read >= 2 && (head[0] & 0xFF) == 0xFE && (head[1] & 0xFF) == 0xFF) {
                charset = StandardCharsets.UTF_16BE;
                if (read > 2) in.unread(head, 2, read - 2);
            } else if (read >= 3 && (head[0] & 0xFF) == 0xEF && (head[1] & 0xFF) == 0xBB && (head[2] & 0xFF) == 0xBF) {
                if (read > 3) in.unread(head, 3, read - 3);
            } else {
                if (read > 0) in.unread(head, 0, read);
            }

            JsonReader reader = new JsonReader(new InputStreamReader(in, charset));
            reader.setLenient(true);

            FileOutputStream fos = new FileOutputStream(tmp);
            Writer w = new OutputStreamWriter(new BufferedOutputStream(fos, 256 * 1024), StandardCharsets.UTF_8);
            try {
                count = parseRoot(reader, w);
                w.flush();
            } finally {
                try {
                    w.close();
                } catch (IOException ignored) {
                }
            }
            if (count == 0) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("没有识别到 MTool 翻译条目（需要含 src / dst 字段的数组）");
            }
            bytes = tmp.length();
            if (!tmp.renameTo(target)) {
                throw new IOException("保存翻译包失败");
            }
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            if (tmp.exists()) //noinspection ResultOfMethodCallIgnored
                tmp.delete();
        }

        Pack p = new Pack();
        p.id = id;
        p.name = cleanName(displayName);
        p.count = count;
        p.bytes = bytes;
        p.enabled = true;
        p.importedAt = System.currentTimeMillis();

        synchronized (this) {
            packs.add(p);
            saveIndex();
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

    private int parseRoot(JsonReader reader, Writer out) throws IOException {
        int count = 0;
        JsonToken t = reader.peek();
        if (t == JsonToken.BEGIN_ARRAY) {
            count = parseArray(reader, out);
        } else if (t == JsonToken.BEGIN_OBJECT) {
            // 兼容 { "translations": [...] } 这类包装，也兼容“单个条目就是对象”的写法
            String src = null;
            String dst = null;
            boolean regex = false;
            boolean caseSensitive = true;
            boolean sawEntry = false;

            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                JsonToken valueType = reader.peek();
                if (valueType == JsonToken.BEGIN_ARRAY) {
                    count += parseArray(reader, out);
                } else if (valueType == JsonToken.BEGIN_OBJECT) {
                    if (parseEntry(reader, out)) count++;
                } else if ("src".equals(name)) {
                    src = readString(reader);
                    sawEntry = true;
                } else if ("dst".equals(name)) {
                    dst = readString(reader);
                    sawEntry = true;
                } else if ("regex".equals(name)) {
                    regex = readBoolean(reader);
                } else if ("case_sensitive".equals(name)) {
                    caseSensitive = readBoolean(reader);
                } else {
                    reader.skipValue();
                }
            }
            reader.endObject();

            if (sawEntry && writeEntry(src, dst, regex, caseSensitive, out)) count++;
            if (count == 0) {
                throw new IOException("不是合法的翻译 json：没有找到 src / dst 条目");
            }
        } else {
            throw new IOException("不是合法的翻译 json：" + t);
        }
        return count;
    }

    private int parseArray(JsonReader reader, Writer out) throws IOException {
        int count = 0;
        reader.beginArray();
        while (reader.hasNext()) {
            if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                if (parseEntry(reader, out)) count++;
            } else {
                reader.skipValue();
            }
        }
        reader.endArray();
        return count;
    }

    private boolean parseEntry(JsonReader reader, Writer out) throws IOException {
        String src = null;
        String dst = null;
        boolean regex = false;
        boolean caseSensitive = true;

        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            if ("src".equals(name)) {
                src = readString(reader);
            } else if ("dst".equals(name)) {
                dst = readString(reader);
            } else if ("regex".equals(name)) {
                regex = readBoolean(reader);
            } else if ("case_sensitive".equals(name)) {
                caseSensitive = readBoolean(reader);
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
        return writeEntry(src, dst, regex, caseSensitive, out);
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

    private static String readString(JsonReader reader) throws IOException {
        JsonToken t = reader.peek();
        switch (t) {
            case STRING:
                return reader.nextString();
            case NULL:
                reader.nextNull();
                return null;
            case NUMBER:
            case BOOLEAN:
                return reader.nextString();
            default:
                reader.skipValue();
                return null;
        }
    }

    private static boolean readBoolean(JsonReader reader) throws IOException {
        JsonToken t = reader.peek();
        switch (t) {
            case BOOLEAN:
                return reader.nextBoolean();
            case STRING:
                return "true".equalsIgnoreCase(reader.nextString());
            case NUMBER:
                return reader.nextInt() != 0;
            default:
                reader.skipValue();
                return false;
        }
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
    public synchronized File getCombinedFile() {
        long rev = revision.get();
        if (combinedRev == rev && combinedFile.exists()) return combinedFile;

        File tmp = new File(dir, "combined.json.tmp");
        FileOutputStream fos = null;
        Writer w = null;
        try {
            fos = new FileOutputStream(tmp);
            w = new OutputStreamWriter(new BufferedOutputStream(fos, 512 * 1024), StandardCharsets.UTF_8);
            w.write('[');
            boolean first = true;
            if (isMasterEnabled()) {
                for (Pack p : packs) {
                    if (!p.enabled) continue;
                    if (!writePack(p, w, first)) continue;
                    first = false;
                }
            }
            w.write(']');
            w.flush();
            w.close();
            w = null;
            if (!tmp.renameTo(combinedFile)) {
                combinedFile.delete();
                if (!tmp.renameTo(combinedFile)) {
                    // 仍然失败：退化为直接覆盖写
                    copyFile(tmp, combinedFile);
                    tmp.delete();
                }
            }
            combinedRev = rev;
        } catch (IOException e) {
            Log.e(TAG, "build combined dict failed", e);
        } finally {
            if (w != null) {
                try {
                    w.close();
                } catch (IOException ignored) {
                }
            }
        }
        return combinedFile;
    }

    /** @return 合法 json 只允许一个首元素，若本包没有写入任何条目返回 false */
    private boolean writePack(Pack p, Writer w, boolean first) throws IOException {
        File f = packFile(p.id);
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
