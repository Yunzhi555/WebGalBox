package com.zansh.webgal.data;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * 存档镜像：每个游戏一份 JSON，存放在 filesDir/saves/。
 *
 * 覆盖安装 APK 不会清空 filesDir，因此换内核、升级自带内核后存档都在。
 * 页面里的 localStorage 通过 /__tr/state 与本文件双向同步。
 */
public class StateStore {

    private static final String TAG = "StateStore";
    public static final int MAX_BYTES = 16 * 1024 * 1024;

    private final File dir;

    public StateStore(Context ctx) {
        dir = new File(ctx.getFilesDir(), "saves");
        if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
    }

    /** 只保留文件系统安全字符，避免异常 gameId 拼出目录穿越路径 */
    private static String safeId(String gameId) {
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

    public File file(String gameId) {
        return new File(dir, safeId(gameId) + ".json");
    }

    public boolean exists(String gameId) {
        File f = file(gameId);
        return f.isFile() && f.length() > 2;
    }

    public long sizeOf(String gameId) {
        File f = file(gameId);
        return f.isFile() ? f.length() : 0;
    }

    public byte[] read(String gameId) {
        File f = file(gameId);
        if (!f.isFile()) return null;
        try {
            FileInputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.min(f.length(), MAX_BYTES));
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
        } catch (IOException e) {
            Log.w(TAG, "read state failed", e);
            return null;
        }
    }

    /** 原子写入；失败时退化为直接覆盖 */
    public boolean write(String gameId, byte[] data) {
        if (data == null || data.length > MAX_BYTES) return false;
        File target = file(gameId);
        File tmp = new File(dir, safeId(gameId) + ".json.tmp");
        try {
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(data);
                out.flush();
            } finally {
                out.close();
            }
            if (tmp.renameTo(target)) return true;
            FileOutputStream direct = new FileOutputStream(target);
            try {
                direct.write(data);
            } finally {
                direct.close();
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return true;
        } catch (IOException e) {
            Log.w(TAG, "write state failed", e);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            return false;
        }
    }

    /** 导出到 SAF 输出流 */
    public boolean exportTo(String gameId, OutputStream out) throws IOException {
        File f = file(gameId);
        if (!f.isFile()) return false;
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return true;
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
