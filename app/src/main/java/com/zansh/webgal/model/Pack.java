package com.zansh.webgal.model;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * 一份已导入的 MTool 格式汉化包（内部已规范化为 JSONL）。
 */
public class Pack {
    public String id;
    /** 所属游戏（Game.id），每个游戏一份独立字典 */
    public String gameId;
    public String name;
    public int count;
    public long bytes;
    public boolean enabled;
    public long importedAt;

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("gameId", gameId);
        o.put("name", name);
        o.put("count", count);
        o.put("bytes", bytes);
        o.put("enabled", enabled);
        o.put("importedAt", importedAt);
        return o;
    }

    public static Pack fromJson(JSONObject o) {
        Pack p = new Pack();
        p.id = o.optString("id", "");
        p.gameId = o.optString("gameId", "");
        p.name = o.optString("name", "未命名翻译");
        p.count = o.optInt("count", 0);
        p.bytes = o.optLong("bytes", 0L);
        p.enabled = o.optBoolean("enabled", true);
        p.importedAt = o.optLong("importedAt", 0L);
        return p;
    }

    public String sizeText() {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(java.util.Locale.CHINA, "%.1f KB", bytes / 1024.0);
        return String.format(java.util.Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024.0);
    }
}
