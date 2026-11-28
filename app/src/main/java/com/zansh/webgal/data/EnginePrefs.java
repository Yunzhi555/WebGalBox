package com.zansh.webgal.data;

import android.content.Context;

/**
 * 双内核模式偏好。
 *
 * 模式 A = 系统 WebView（Android System WebView，本身即 Chromium）；
 * 模式 B = 随包分发的 GeckoView。
 */
public final class EnginePrefs {

    public static final int MODE_WEBVIEW = 0;
    public static final int MODE_GECKO = 1;

    private static final String PREFS = "webgal_engine";
    private static final String KEY_MODE = "mode";

    private EnginePrefs() {
    }

    public static int getMode(Context ctx) {
        int m = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MODE, MODE_WEBVIEW);
        return m == MODE_GECKO ? MODE_GECKO : MODE_WEBVIEW;
    }

    public static void setMode(Context ctx, int mode) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_MODE, mode == MODE_GECKO ? MODE_GECKO : MODE_WEBVIEW).apply();
    }

    public static String displayName(Context ctx) {
        return getMode(ctx) == MODE_GECKO ? "自带 GeckoView" : "系统 WebView（Chromium）";
    }

    public static String shortName(Context ctx) {
        return getMode(ctx) == MODE_GECKO ? "Gecko" : "系统内核";
    }
}
