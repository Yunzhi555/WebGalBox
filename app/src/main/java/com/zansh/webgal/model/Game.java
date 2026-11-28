package com.zansh.webgal.model;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/**
 * 一个已添加到游戏库的本地网页游戏。
 *
 * 直接保存游戏根目录的绝对路径（FilePicker 是路径式选择器），
 * 入口 html 保存为相对根目录的路径。
 */
public class Game {
    public String id;
    public String name;
    /** 游戏根目录绝对路径 */
    public String rootPath;
    /** 相对根目录的入口 html 路径，例如 "index.html" 或 "sub/index.html" */
    public String entryPath;
    /** 本地服务的固定端口：保证 origin 稳定，从而 localStorage 存档不丢 */
    public int port;
    public long addedAt;
    public long lastPlayed;

    public Game() {
    }

    public Game(String name, String rootPath, String entryPath) {
        this.id = UUID.randomUUID().toString();
        this.name = name;
        this.rootPath = rootPath;
        this.entryPath = entryPath;
        this.addedAt = System.currentTimeMillis();
        this.lastPlayed = 0L;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("rootPath", rootPath);
        o.put("entryPath", entryPath);
        o.put("port", port);
        o.put("addedAt", addedAt);
        o.put("lastPlayed", lastPlayed);
        return o;
    }

    public static Game fromJson(JSONObject o) {
        Game g = new Game();
        g.id = o.optString("id", UUID.randomUUID().toString());
        g.name = o.optString("name", "未命名游戏");
        g.rootPath = o.optString("rootPath", "");
        g.entryPath = o.optString("entryPath", "index.html");
        g.port = o.optInt("port", 0);
        g.addedAt = o.optLong("addedAt", 0L);
        g.lastPlayed = o.optLong("lastPlayed", 0L);
        return g;
    }

    /** 显示用的入口文件名 */
    public String entryFileName() {
        if (entryPath == null) return "index.html";
        int i = entryPath.lastIndexOf('/');
        return i < 0 ? entryPath : entryPath.substring(i + 1);
    }
}
