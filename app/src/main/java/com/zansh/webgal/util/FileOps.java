package com.zansh.webgal.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 文件工具：路径计算、入口查找、复制、删除、简单搜索。
 *
 * 浏览/列表/选择全部交给 FilePicker 库，这里只做纯文件系统操作。
 */
public final class FileOps {

    private FileOps() {
    }

    public static String relative(File root, File file) {
        try {
            String r = root.getCanonicalPath();
            String f = file.getCanonicalPath();
            if (f.equals(r)) return "";
            if (f.startsWith(r + File.separator)) {
                return f.substring(r.length() + 1).replace(File.separatorChar, '/');
            }
        } catch (IOException ignored) {
        }
        String rp = root.getAbsolutePath();
        String fp = file.getAbsolutePath();
        if (fp.startsWith(rp + File.separator)) {
            return fp.substring(rp.length() + 1).replace(File.separatorChar, '/');
        }
        return file.getName();
    }

    public static boolean isInside(File root, File file) {
        try {
            String r = root.getCanonicalPath();
            String f = file.getCanonicalPath();
            return f.equals(r) || f.startsWith(r + File.separator);
        } catch (IOException e) {
            return false;
        }
    }

    /** 根目录直接找 index.html / index.htm */
    public static File findIndex(File dir) {
        File h = new File(dir, "index.html");
        if (h.isFile()) return h;
        h = new File(dir, "index.htm");
        return h.isFile() ? h : null;
    }

    /**
     * 在 depth 层内找 html 文件（不含 index.*），按相对路径排序。
     */
    public static List<File> findHtml(File dir, int depth) {
        List<File> out = new ArrayList<>();
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[]{dir, 0});
        while (!queue.isEmpty()) {
            Object[] cur = queue.poll();
            File d = (File) cur[0];
            int level = (Integer) cur[1];
            File[] list = d.listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (f.isDirectory()) {
                    if (level + 1 < depth && !f.getName().startsWith(".")) {
                        queue.add(new Object[]{f, level + 1});
                    }
                } else if (isHtml(f.getName())) {
                    if (!"index.html".equalsIgnoreCase(f.getName())
                            && !"index.htm".equalsIgnoreCase(f.getName())) {
                        out.add(f);
                    }
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath());
            }
        });
        return out;
    }

    public static boolean isHtml(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".html") || n.endsWith(".htm") || n.endsWith(".xhtml");
    }

    public static boolean copyRecursive(File src, File dst) {
        if (src.isDirectory()) {
            if (!dst.exists() && !dst.mkdirs()) return false;
            File[] children = src.listFiles();
            if (children == null) return true;
            for (File c : children) {
                if (!copyRecursive(c, new File(dst, c.getName()))) return false;
            }
            return true;
        }
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) return false;
        try {
            FileInputStream in = new FileInputStream(src);
            try {
                FileOutputStream out = new FileOutputStream(dst);
                try {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    out.flush();
                } finally {
                    out.close();
                }
            } finally {
                in.close();
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!deleteRecursive(c)) return false;
                }
            }
        }
        return f.delete();
    }

    /** 简单搜索：名称包含关键字，限制深度与数量，按路径排序 */
    public static List<File> search(File dir, String keyword, int maxDepth, int maxResults) {
        List<File> out = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) return out;
        String q = keyword.trim().toLowerCase(Locale.ROOT);
        ArrayDeque<Object[]> queue = new ArrayDeque<>();
        queue.add(new Object[]{dir, 0});
        while (!queue.isEmpty() && out.size() < maxResults) {
            Object[] cur = queue.poll();
            File d = (File) cur[0];
            int level = (Integer) cur[1];
            File[] list = d.listFiles();
            if (list == null) continue;
            for (File f : list) {
                if (out.size() >= maxResults) break;
                if (f.getName().toLowerCase(Locale.ROOT).contains(q)) out.add(f);
                if (f.isDirectory() && level + 1 < maxDepth && !f.getName().startsWith(".")) {
                    queue.add(new Object[]{f, level + 1});
                }
            }
        }
        Collections.sort(out, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getAbsolutePath().compareToIgnoreCase(b.getAbsolutePath());
            }
        });
        return out;
    }

    public static String sizeText(File f) {
        if (!f.isFile()) return "";
        long b = f.length();
        if (b < 1024) return b + " B";
        if (b < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", b / 1024.0);
        return String.format(Locale.CHINA, "%.1f MB", b / 1024.0 / 1024.0);
    }
}
