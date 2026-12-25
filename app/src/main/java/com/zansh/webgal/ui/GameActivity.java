package com.zansh.webgal.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

import com.zansh.webgal.R;
import com.zansh.webgal.data.CompatPrefs;
import com.zansh.webgal.data.DiagLog;
import com.zansh.webgal.data.EnginePrefs;
import com.zansh.webgal.data.GameStore;
import com.zansh.webgal.data.PackStore;
import com.zansh.webgal.data.StateStore;
import com.zansh.webgal.http.GameServer;
import com.zansh.webgal.model.Game;
import com.zansh.webgal.web.GameEngine;
import com.zansh.webgal.web.GeckoEngine;
import com.zansh.webgal.web.WebViewEngine;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URLEncoder;

/**
 * 游戏运行界面：本地 HTTP 服务 + 双内核（系统 WebView / GeckoView）。
 *
 * 存档由服务端注入脚本自动落盘；本类只负责启动服务、创建内核、导出备份。
 */
public class GameActivity extends AppCompatActivity {

    public static final String EXTRA_GAME_ID = "game_id";
    public static final String EXTRA_SELFTEST = "selftest";

    private static final String TAG = "GameActivity";
    private static final int REQ_EXPORT = 2001;
    private static final int REQ_PACKS = 2002;
    private static final int REQ_EXPORT_LOG = 2003;

    private Game game;
    private boolean selftest;
    private File root;
    private String gameId;

    private GameServer server;
    private PackStore packs;
    private StateStore states;
    private GameEngine engine;

    private DiagLog diag;
    private FrameLayout engineHost;
    private View loading;
    private TextView loadingText;
    private View errorBox;
    private TextView errorText;
    private FrameLayout fullscreenHost;
    private boolean fullscreenActive;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_game);

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        hideSystemBars();

        diag = DiagLog.get(this);
        selftest = getIntent().getBooleanExtra(EXTRA_SELFTEST, false);
        packs = PackStore.get(this);
        states = new StateStore(this);

        engineHost = findViewById(R.id.engineHost);
        loading = findViewById(R.id.loading);
        loadingText = findViewById(R.id.loadingText);
        errorBox = findViewById(R.id.errorBox);
        errorText = findViewById(R.id.errorText);
        fullscreenHost = findViewById(R.id.fullscreen);

        findViewById(R.id.btnRetry).setOnClickListener(v -> recreate());
        findViewById(R.id.btnMenu).setOnClickListener(this::showMenu);
        findViewById(R.id.btnMenu).setAlpha(0.42f);

        if (selftest) {
            gameId = "selftest";
            root = new File(getFilesDir(), "selftest-root");
            if (!root.exists()) //noinspection ResultOfMethodCallIgnored
                root.mkdirs();
        } else {
            String id = getIntent().getStringExtra(EXTRA_GAME_ID);
            game = GameStore.get(this).get(id);
            if (game == null) {
                toast("游戏记录不存在");
                finish();
                return;
            }
            game.lastPlayed = System.currentTimeMillis();
            GameStore.get(this).update(game);
            gameId = game.id;
            root = new File(game.rootPath);
            if (!root.isDirectory()) {
                showError("游戏目录不存在或存储权限已失效。\n请回首页重新添加这个游戏目录。");
                return;
            }
        }

        if (!startServer()) {
            diag.add("启动", "本地服务启动失败：端口被占用");
            showError("无法启动本地服务（端口被占用）。\n请退出后重试。");
            return;
        }

        diag.add("启动", "游戏=" + (game != null ? game.name + " (" + game.id + ")" : "内核自检")
                + " · 入口=" + (game != null ? game.entryPath : "__tr/selftest")
                + " · 内核=" + EnginePrefs.displayName(this)
                + " · TyranoCompat=" + CompatPrefs.isTyranoCompatEnabled(this)
                + " · 端口=" + server.port());
        try {
            int total = 0;
            StringBuilder sb = new StringBuilder();
            for (com.zansh.webgal.model.Pack p : packs.list(gameId)) {
                if (p.enabled) {
                    total += p.count;
                    if (sb.length() > 0) sb.append("、");
                    sb.append(p.name).append("(").append(p.count).append("条)");
                }
            }
            diag.add("汉化", "已启用汉化包 " + (sb.length() == 0 ? "无" : sb.toString())
                    + " · 全局开关=" + (packs.isMasterEnabled() ? "开" : "关")
                    + " · 条目合计=" + total);
        } catch (Exception e) {
            diag.add("汉化", "读取汉化包信息失败：" + e);
        }

        if (!setupEngine()) return;

        // 预热字典
        new Thread(() -> {
            try {
                packs.getCombinedFile(gameId);
            } catch (Exception ignored) {
            }
        }, "tr-prewarm").start();

        loadGame();
    }

    private boolean startServer() {
        int base;
        if (game != null) {
            base = game.port > 0 ? game.port : GameStore.suggestPort(game);
        } else {
            base = 8899;
        }
        for (int i = 0; i < 30; i++) {
            int p = base + i;
            GameServer s = new GameServer(root, packs, getAssets(), states, gameId,
                    CompatPrefs.isTyranoCompatEnabled(this), diag);
            try {
                s.start(p);
                server = s;
                if (game != null && game.port != s.port()) {
                    game.port = s.port();
                    GameStore.get(this).update(game);
                }
                return true;
            } catch (IOException e) {
                s.stop();
                Log.w(TAG, "bind port " + p + " failed", e);
            }
        }
        return false;
    }

    private boolean setupEngine() {
        final int mode = EnginePrefs.getMode(this);
        loadingText.setText(mode == EnginePrefs.MODE_GECKO
                ? "正在启动 GeckoView 内核…"
                : "正在启动游戏…");

        GameEngine.Listener listener = new GameEngine.Listener() {
            @Override
            public void onPageStarted() {
                if (loading != null) loading.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished() {
                if (loading != null) loading.setVisibility(View.GONE);
            }

            @Override
            public void onError(String message) {
                diag.add("引擎", "页面错误：" + message);
                showError(message);
            }

            @Override
            public void onFullscreen(boolean fullscreen) {
                fullscreenActive = fullscreen;
                View menu = findViewById(R.id.btnMenu);
                if (menu != null) menu.setVisibility(fullscreen ? View.GONE : View.VISIBLE);
                // 游戏界面始终沉浸；退出网页全屏后不要把系统栏留在屏幕上
                hideSystemBars();
            }

            @Override
            public void onExternalUrl(String url) {
                openExternal(url);
            }
        };

        try {
            if (mode == EnginePrefs.MODE_GECKO) {
                engine = new GeckoEngine(this, listener);
            } else {
                engine = new WebViewEngine(this, fullscreenHost, listener);
            }
        } catch (Throwable t) {
            Log.e(TAG, "create engine failed", t);
            showError("自带 GeckoView 内核启动失败：\n" + t.getMessage()
                    + "\n\n可在首页「内核」里切换为系统 WebView。");
            return false;
        }

        if (engine.view() != null) {
            engineHost.addView(engine.view(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        return true;
    }

    private void loadGame() {
        if (server == null || engine == null) return;
        String url;
        String base = "http://127.0.0.1:" + server.port();
        String token = server.token();
        if (selftest) {
            url = base + "/__tr/selftest?__wgb=" + token;
        } else {
            url = base + "/" + encodePath(game.entryPath) + "?__wgb=" + token;
        }
        Log.i(TAG, "load " + url);
        engine.load(url);
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        int idx = 0;
        menu.getMenu().add(0, 1, idx++, "汉化库 / 切换翻译");
        menu.getMenu().add(0, 2, idx++, "重新载入页面");
        boolean landscape = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        menu.getMenu().add(0, 3, idx++, landscape ? "切换为竖屏（会自动旋转）" : "切换为横屏");
        menu.getMenu().add(0, 4, idx++, "内核自检（音视频/全屏）");
        if (!selftest) {
            menu.getMenu().add(0, 5, idx++, "导出存档备份");
        }
        menu.getMenu().add(0, 9, idx++, "运行日志（复制 / 导出 TXT）");
        menu.getMenu().add(0, 6, idx++, "切换内核（重开生效）");
        menu.getMenu().add(0, 8, idx++, "Tyrano 兼容模式：" + (CompatPrefs.isTyranoCompatEnabled(this) ? "已开启" : "已关闭")
                + "（桌面版存档）");
        menu.getMenu().add(0, 7, idx++, "退出游戏");
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    startActivityForResult(new Intent(GameActivity.this, PackActivity.class)
                            .putExtra(PackActivity.EXTRA_GAME_ID, gameId)
                            .putExtra(PackActivity.EXTRA_GAME_NAME, game != null ? game.name : "内核自检"), REQ_PACKS);
                    return true;
                case 2:
                    if (engine == null) {
                        recreate();
                    } else {
                        if (loading != null) loading.setVisibility(View.VISIBLE);
                        if (errorBox != null) errorBox.setVisibility(View.GONE);
                        engine.reload();
                    }
                    return true;
                case 3: {
                    boolean land = getResources().getConfiguration().orientation
                            == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
                    setRequestedOrientation(land
                            ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                            : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    return true;
                }
                case 4:
                    startActivity(new Intent(this, GameActivity.class)
                            .putExtra(EXTRA_SELFTEST, true));
                    return true;
                case 5:
                    exportSave();
                    return true;
                case 9:
                    showLogDialog();
                    return true;
                case 6: {
                    int current = EnginePrefs.getMode(this);
                    EnginePrefs.setMode(this, current == EnginePrefs.MODE_GECKO
                            ? EnginePrefs.MODE_WEBVIEW : EnginePrefs.MODE_GECKO);
                    toast("已切换为 " + EnginePrefs.displayName(this) + "，正在重开…");
                    recreate();
                    return true;
                }
                case 8: {
                    boolean on = !CompatPrefs.isTyranoCompatEnabled(this);
                    CompatPrefs.setTyranoCompatEnabled(this, on);
                    toast(on ? "已开启 Tyrano 桌面版兼容，正在重新载入…" : "已关闭 Tyrano 兼容，正在重新载入…");
                    recreate();
                    return true;
                }
                case 7:
                    confirmExit();
                    return true;
            }
            return false;
        });
        menu.show();
    }

    private void showLogDialog() {
        final String text = diag.dump();
        TextView tv = new TextView(this);
        tv.setText(text.isEmpty() ? "暂无日志" : text);
        tv.setTextSize(11f);
        tv.setTextColor(0xFFE8E2F5);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(14), dp(10), dp(14), dp(10));

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(tv, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("运行日志（" + (text.length() / 1024 + 1) + " KB）")
                .setView(sv)
                .setPositiveButton("复制", (d, w) -> {
                    String latest = diag.dump();
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("WebGalBox 运行日志", latest));
                        toast("日志已复制，可直接粘贴反馈");
                    } else {
                        toast("复制失败：系统剪贴板不可用");
                    }
                })
                .setNeutralButton("导出 TXT", (d, w) -> exportLogTxt())
                .setNegativeButton("关闭", null)
                .show();
    }

    private void exportLogTxt() {
        String name = game != null && game.name != null
                ? game.name.replaceAll("[\\\\/:*?\"<>|]", "_") : "selftest";
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TITLE, "WebGalBox-日志-" + name + "-" + System.currentTimeMillis() + ".txt");
        try {
            startActivityForResult(intent, REQ_EXPORT_LOG);
        } catch (ActivityNotFoundException e) {
            toast("系统没有可用的文件保存器");
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void exportSave() {
        if (game == null) return;
        if (!states.exists(game.id)) {
            toast("还没有生成存档（进入游戏玩一会儿后会自动保存）");
            return;
        }
        String name = game.name == null ? "galgame" : game.name.replaceAll("[\\\\/:*?\"<>|]", "_");
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, name + "-存档-" + System.currentTimeMillis() + ".json");
        try {
            startActivityForResult(intent, REQ_EXPORT);
        } catch (ActivityNotFoundException e) {
            toast("系统没有可用的文件保存器");
        }
    }

    private void confirmExit() {
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("退出游戏")
                .setMessage("存档会自动保存在本机，不会丢失。确定要退出吗？")
                .setNegativeButton("继续游戏", null)
                .setPositiveButton("退出", (d, w) -> finish())
                .show();
    }

    private void openExternal(String url) {
        try {
            Intent intent;
            if (url.startsWith("http://") || url.startsWith("https://")) {
                intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            } else {
                intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                if (intent.resolveActivity(getPackageManager()) == null) {
                    String fallback = intent.getStringExtra("browser_fallback_url");
                    if (fallback != null) intent = new Intent(Intent.ACTION_VIEW, Uri.parse(fallback));
                }
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            toast("无法打开外部链接");
        }
    }

    private void showError(String message) {
        if (loading != null) loading.setVisibility(View.GONE);
        if (errorBox == null) return;
        errorBox.setVisibility(View.VISIBLE);
        errorText.setText(message);
    }

    private void hideSystemBars() {
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(
                getWindow(), getWindow().getDecorView());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        c.hide(WindowInsetsCompat.Type.systemBars());
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @Override
    public void onBackPressed() {
        if (fullscreenActive && engine != null) {
            engine.exitFullscreen();
            return;
        }
        if (engine != null && engine.canGoBack()) {
            engine.goBack();
            return;
        }
        confirmExit();
    }

    @Override
    protected void onPause() {
        if (engine != null) engine.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (engine != null) engine.onResume();
    }

    @Override
    protected void onDestroy() {
        if (server != null) {
            server.stop();
            server = null;
        }
        if (engine != null) {
            engine.destroy();
            engine = null;
        }
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_EXPORT_LOG) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(data.getData());
                    if (out != null && diag.exportTo(out)) {
                        toast("日志已导出为 TXT");
                    } else {
                        toast("导出失败");
                    }
                } catch (Exception e) {
                    toast("导出失败：" + e.getMessage());
                } finally {
                    if (out != null) {
                        try {
                            out.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return;
        }
        if (requestCode == REQ_EXPORT) {
            if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null && game != null) {
                OutputStream out = null;
                try {
                    out = getContentResolver().openOutputStream(data.getData());
                    if (out != null && states.exportTo(game.id, out)) {
                        toast("存档已导出");
                    } else {
                        toast("导出失败：还没有存档");
                    }
                } catch (Exception e) {
                    toast("导出失败：" + e.getMessage());
                } finally {
                    if (out != null) {
                        try {
                            out.close();
                        } catch (IOException ignored) {
                        }
                    }
                }
            }
            return;
        }
        if (engine != null && engine.onActivityResult(requestCode, resultCode, data)) return;
        super.onActivityResult(requestCode, resultCode, data);
    }

    private static String encodePath(String path) {
        StringBuilder sb = new StringBuilder();
        if (path == null) return "";
        for (String seg : path.split("/")) {
            if (seg.isEmpty()) continue;
            if (sb.length() > 0) sb.append('/');
            try {
                sb.append(URLEncoder.encode(seg, "UTF-8").replace("+", "%20"));
            } catch (Exception e) {
                sb.append(seg);
            }
        }
        return sb.toString();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
