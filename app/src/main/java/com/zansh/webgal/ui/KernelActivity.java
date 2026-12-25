package com.zansh.webgal.ui;

import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.webkit.WebView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.zansh.webgal.BuildConfig;
import com.zansh.webgal.R;
import com.zansh.webgal.data.CompatPrefs;
import com.zansh.webgal.data.EnginePrefs;
import com.zansh.webgal.web.GeckoEngine;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内核设置：模式切换、系统 WebView 检查/引导更新、自带 GeckoView 版本检查。
 */
public class KernelActivity extends AppCompatActivity {

    private static final String GECKO_METADATA =
            "https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/maven-metadata.xml";
    private static final String WEBVIEW_PACKAGE = "com.google.android.webview";

    private RadioButton rbWeb;
    private RadioButton rbGecko;
    private TextView tvWebInfo;
    private TextView tvGeckoInfo;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_kernel);

        rbWeb = findViewById(R.id.rbWeb);
        rbGecko = findViewById(R.id.rbGecko);
        tvWebInfo = findViewById(R.id.tvWebInfo);
        tvGeckoInfo = findViewById(R.id.tvGeckoInfo);

        RadioGroup group = findViewById(R.id.modeGroup);
        if (EnginePrefs.getMode(this) == EnginePrefs.MODE_GECKO) {
            rbGecko.setChecked(true);
        } else {
            rbWeb.setChecked(true);
        }
        group.setOnCheckedChangeListener((g, checkedId) -> {
            EnginePrefs.setMode(this, checkedId == R.id.rbGecko
                    ? EnginePrefs.MODE_GECKO : EnginePrefs.MODE_WEBVIEW);
            toast("已切换为 " + EnginePrefs.displayName(this) + "，重新进入游戏生效");
        });

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        findViewById(R.id.btnCheckWeb).setOnClickListener(v -> checkWebView());
        findViewById(R.id.btnWebSettings).setOnClickListener(v -> openWebViewSettings());
        findViewById(R.id.btnCheckGecko).setOnClickListener(v -> checkGecko());
        findViewById(R.id.btnGeckoHelp).setOnClickListener(v -> showGeckoHelp());
        findViewById(R.id.btnSelftest).setOnClickListener(v ->
                startActivity(new Intent(this, GameActivity.class)
                        .putExtra(GameActivity.EXTRA_SELFTEST, true)));
        findViewById(R.id.btnFreeMemory).setOnClickListener(v -> confirmFreeMemory());

        SwitchCompat swTyrano = findViewById(R.id.swTyranoCompat);
        swTyrano.setChecked(CompatPrefs.isTyranoCompatEnabled(this));
        swTyrano.setOnCheckedChangeListener((buttonView, isChecked) -> {
            CompatPrefs.setTyranoCompatEnabled(this, isChecked);
            toast(isChecked ? "已开启 Tyrano 桌面版兼容，重新进入游戏生效"
                    : "已关闭 Tyrano 桌面版兼容，重新进入游戏生效");
        });

        showWebViewInfo();
        showGeckoInfo();
    }

    // ------------------------------------------------------------------ 模式 A

    private void showWebViewInfo() {
        PackageInfo pi = WebView.getCurrentWebViewPackage();
        if (pi == null) {
            tvWebInfo.setText("未检测到系统 WebView。\n模式 A 不可用，请使用模式 B。");
            return;
        }
        tvWebInfo.setText("当前内核：" + pi.packageName + "\n版本：" + pi.versionName
                + "\n\n模式 A 使用设备自带的 Android System WebView（Chromium 内核），"
                + "随系统更新。");
    }

    private void checkWebView() {
        PackageInfo pi = WebView.getCurrentWebViewPackage();
        if (pi == null) {
            toast("未检测到系统 WebView");
            return;
        }
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("系统 WebView")
                .setMessage("当前版本：" + pi.versionName + "\n包名：" + pi.packageName
                        + "\n\n可以从应用商店更新系统 WebView；部分系统在「设置 → 应用 → Android System WebView」里更新。")
                .setNegativeButton("关闭", null)
                .setNeutralButton("WebView 设置", (d, w) -> openWebViewSettings())
                .setPositiveButton("去应用商店", (d, w) -> openWebViewStore())
                .show();
    }

    private void openWebViewStore() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + WEBVIEW_PACKAGE)));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + WEBVIEW_PACKAGE)));
            } catch (Exception e2) {
                toast("无法打开应用商店，请手动更新系统 WebView");
            }
        }
    }

    private void openWebViewSettings() {
        try {
            startActivity(new Intent("android.settings.WEBVIEW_SETTINGS"));
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + WEBVIEW_PACKAGE));
                startActivity(i);
            } catch (Exception e2) {
                toast("无法打开系统设置");
            }
        }
    }

    // ------------------------------------------------------------------ 模式 B

    private void showGeckoInfo() {
        tvGeckoInfo.setText("随包版本：" + BuildConfig.GECKOVIEW_VERSION
                + "\n架构：arm64-v8a（单 ABI 分包）\n\nGeckoView 是编译期打包的原生内核，"
                + "升级方式 = 覆盖安装携带新内核的新版 APK；应用数据（含存档）会保留。");
    }

    private void checkGecko() {
        tvGeckoInfo.setText("正在检查 Mozilla 官方仓库…");
        new Thread(() -> {
            String latest = null;
            String error = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(GECKO_METADATA).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", "WebGalRunner");
                BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                Matcher m = Pattern.compile("<latest>([^<]+)</latest>").matcher(sb);
                if (m.find()) latest = m.group(1);
                if (latest == null) {
                    m = Pattern.compile("<release>([^<]+)</release>").matcher(sb);
                    if (m.find()) latest = m.group(1);
                }
            } catch (Exception e) {
                error = e.getMessage();
            } finally {
                if (conn != null) conn.disconnect();
            }

            final String fl = latest;
            final String fe = error;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                showGeckoInfo();
                if (fl == null) {
                    toast("检查失败：" + (fe == null ? "无法解析版本" : fe));
                    return;
                }
                boolean newer = major(fl) > major(BuildConfig.GECKOVIEW_VERSION);
                String msg = "随包版本：" + BuildConfig.GECKOVIEW_VERSION
                        + "\nMozilla 最新稳定版：" + fl + "\n\n"
                        + (newer
                        ? "发现更新。GeckoView 无法在运行时热替换，请安装携带新内核的新版 APK（覆盖安装，存档保留）。"
                        : "当前随包内核已是最新（或更新）。");
                new AlertDialog.Builder(KernelActivity.this, R.style.DialogDark)
                        .setTitle("自带内核检查")
                        .setMessage(msg)
                        .setNegativeButton("关闭", null)
                        .setPositiveButton("查看版本页", (d, w) -> openGeckoVersions())
                        .show();
            });
        }, "gecko-check").start();
    }

    private static int major(String v) {
        try {
            return Integer.parseInt(v.split("\\.")[0]);
        } catch (Exception e) {
            return 0;
        }
    }

    private void showGeckoHelp() {
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("如何更新自带内核")
                .setMessage("GeckoView 的原生库和 Java 代码在编译期打进 APK，Android 不允许运行时替换。\n\n"
                        + "升级方式：安装携带新版 GeckoView 的新版 APK（同一个 applicationId、同一签名，覆盖安装）。\n\n"
                        + "覆盖安装不会清除应用数据目录，游戏库与存档（filesDir/saves）都会保留。")
                .setNegativeButton("关闭", null)
                .setPositiveButton("版本页", (d, w) -> openGeckoVersions())
                .show();
    }

    private void openGeckoVersions() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(
                    "https://maven.mozilla.org/maven2/org/mozilla/geckoview/geckoview/")));
        } catch (Exception e) {
            toast("无法打开浏览器");
        }
    }

    // ------------------------------------------------------------------ 内存

    private void confirmFreeMemory() {
        boolean initialized = GeckoEngine.isRuntimeInitialized();
        new AlertDialog.Builder(this, R.style.DialogDark)
                .setTitle("释放内核内存")
                .setMessage("会把常驻的自带 GeckoView 内核（内容进程、JIT 缓存）从内存中释放。\n\n"
                        + "· 下次用模式 B 进游戏时会重新初始化，启动慢几秒\n"
                        + "· 游戏库、存档都不受影响\n"
                        + "· 如果游戏还在后台运行，请先退出游戏\n\n"
                        + (initialized
                        ? "当前检测到自带内核仍在内存中。"
                        : "当前没有已初始化的自带内核；系统 WebView 是随游戏创建/销毁的，退出游戏后会自动释放。"))
                .setNegativeButton("取消", null)
                .setPositiveButton("释放", (d, w) -> {
                    boolean had = GeckoEngine.isRuntimeInitialized();
                    GeckoEngine.releaseSharedRuntime();
                    toast(had ? "已释放自带内核内存" : "没有可释放的内核内存");
                })
                .show();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
