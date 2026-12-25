package com.zansh.webgal.data;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * 运行日志（用于问题反馈）：把 App、本地服务、注入脚本的事件汇总成一份文本。
 *
 * - 内存里保留最近一段日志（有上限，避免占内存）；同时追加到 filesDir/logs/latest.log。
 * - 只记录本机运行信息，不包含任何网络上传逻辑；是否复制/导出由用户自己决定。
 */
public final class DiagLog {

    private static final String TAG = "DiagLog";
    private static final int MAX_LINES = 3000;
    private static final int MAX_CHARS = 320 * 1024;
    private static final long MAX_FILE_BYTES = 1024 * 1024;
    private static final int MAX_LINE_CHARS = 2000;

    private static DiagLog sInstance;

    public static synchronized DiagLog get(Context ctx) {
        if (sInstance == null) sInstance = new DiagLog(ctx.getApplicationContext());
        return sInstance;
    }

    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final File file;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private int chars;
    private long fileBytes;

    private DiagLog(Context ctx) {
        file = new File(new File(ctx.getFilesDir(), "logs"), "latest.log");
        File dir = file.getParentFile();
        if (dir != null && !dir.exists()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        // 每次进程新建日志文件，避免无限增长
        try {
            FileOutputStream fos = new FileOutputStream(file, false);
            fos.close();
        } catch (IOException ignored) {
        }
        fileBytes = 0;
        writeRaw("===== WebGalBox 运行日志 =====");
        writeRaw("App " + versionName(ctx) + " · Android " + Build.VERSION.RELEASE
                + " (API " + Build.VERSION.SDK_INT + ") · " + Build.MANUFACTURER + " " + Build.MODEL);
        writeRaw("时间 " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
    }

    private static String versionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "?" : pi.versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** 追加一条日志；多行内容会按行拆开，每条都带时间与标签。 */
    public synchronized void add(String tag, String message) {
        if (message == null) message = "";
        String[] parts = message.split("\\r?\\n");
        if (parts.length == 0) parts = new String[]{""};
        for (String p : parts) {
            if (p == null) p = "";
            if (p.length() > MAX_LINE_CHARS) p = p.substring(0, MAX_LINE_CHARS) + "…";
            String line = timeFormat.format(new Date()) + " [" + tag + "] " + p;
            appendLine(line);
            writeRaw(line);
        }
    }

    public void add(String tag, String message, Throwable t) {
        add(tag, message + (t == null ? "" : "：" + t));
    }

    private void appendLine(String line) {
        lines.addLast(line);
        chars += line.length();
        while (lines.size() > MAX_LINES || chars > MAX_CHARS) {
            String old = lines.pollFirst();
            if (old == null) break;
            chars -= old.length();
        }
    }

    private void writeRaw(String line) {
        if (file == null) return;
        try {
            if (fileBytes > MAX_FILE_BYTES) {
                // 文件太大就重开，只保留内存中的最近日志
                FileOutputStream reset = new FileOutputStream(file, false);
                reset.close();
                fileBytes = 0;
            }
            FileOutputStream fos = new FileOutputStream(file, true);
            try {
                byte[] b = (line + "\n").getBytes(StandardCharsets.UTF_8);
                fos.write(b);
                fileBytes += b.length;
            } finally {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "write log failed", e);
        }
    }

    /** 当前内存中的完整日志文本 */
    public synchronized String dump() {
        StringBuilder sb = new StringBuilder(Math.min(chars + 64, MAX_CHARS + 64));
        for (String s : lines) sb.append(s).append('\n');
        return sb.toString();
    }

    public synchronized boolean exportTo(OutputStream out) {
        try {
            out.write(dump().getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
