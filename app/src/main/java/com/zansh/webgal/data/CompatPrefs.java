package com.zansh.webgal.data;

import android.content.Context;

/**
 * 可选兼容开关（默认全部关闭，不影响原有行为）。
 *
 * Tyrano 桌面版兼容：给 TyranoBuilder / TyranoStudio 导出的 Electron 结构游戏
 * 提供网页端的存档环境（改写响应中的 configSave + 注入轻量 Node/Electron 垫片），
 * 不改动游戏目录里的任何文件。
 */
public final class CompatPrefs {

    private static final String PREFS = "webgal_compat";
    private static final String KEY_TYRANO = "tyrano_desktop_compat";

    private CompatPrefs() {
    }

    public static boolean isTyranoCompatEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_TYRANO, false);
    }

    public static void setTyranoCompatEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_TYRANO, enabled).apply();
    }
}
