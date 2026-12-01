package com.zansh.webgal.web;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.util.Log;
import android.view.View;
import android.widget.EditText;

import androidx.appcompat.app.AlertDialog;

import com.zansh.webgal.R;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;

import java.util.Locale;

/**
 * 模式 B：随包分发的 GeckoView。
 *
 * 注意：GeckoView 128 没有 evaluateJS，因此本类不提供任何 JS 求值能力；
 * 汉化与存档完全由服务端注入的脚本完成，与系统 WebView 模式一致。
 */
public class GeckoEngine implements GameEngine {

    private static final String TAG = "GeckoEngine";
    private static final int REQ_FILE_PROMPT = 3002;

    private static GeckoRuntime sRuntime;

    private final Activity activity;
    private final Listener listener;
    private final GeckoView view;
    private final GeckoSession session;

    private boolean destroyed;
    private boolean canGoBack;

    private GeckoResult<GeckoSession.PromptDelegate.PromptResponse> filePromptResult;
    private GeckoSession.PromptDelegate.FilePrompt filePrompt;

    public GeckoEngine(Activity activity, Listener listener) {
        this.activity = activity;
        this.listener = listener;

        GeckoRuntime runtime = runtime(activity);

        session = new GeckoSession();
        session.open(runtime);

        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s,
                                                          GeckoSession.NavigationDelegate.LoadRequest request) {
                String uri = request.uri;
                if (uri == null) return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                if (isLocal(uri)) return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                String lower = uri.toLowerCase(Locale.ROOT);
                if (lower.startsWith("http://") || lower.startsWith("https://")) {
                    listener.onExternalUrl(uri);
                    return GeckoResult.fromValue(AllowOrDeny.DENY);
                }
                if (lower.startsWith("about:") || lower.startsWith("javascript:")
                        || lower.startsWith("data:") || lower.startsWith("blob:")) {
                    return GeckoResult.fromValue(AllowOrDeny.ALLOW);
                }
                listener.onExternalUrl(uri);
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }

            @Override
            public GeckoResult<String> onLoadError(GeckoSession s, String uri, WebRequestError error) {
                String msg = error == null ? "" : (error.code + " " + error.getMessage());
                listener.onError("游戏页面加载失败\n" + msg);
                return null;
            }

            @Override
            public void onCanGoBack(GeckoSession s, boolean value) {
                canGoBack = value;
            }
        });

        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(GeckoSession s, String url) {
                listener.onPageStarted();
            }

            @Override
            public void onPageStop(GeckoSession s, boolean success) {
                if (success) listener.onPageFinished();
            }

            @Override
            public void onProgressChange(GeckoSession s, int progress) {
            }
        });

        session.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onFullScreen(GeckoSession s, boolean fullScreen) {
                listener.onFullscreen(fullScreen);
            }

            @Override
            public void onCrash(GeckoSession s) {
                listener.onError("Gecko 内核进程异常退出。\n点下面按钮重新进入。");
            }

            @Override
            public void onKill(GeckoSession s) {
                listener.onError("Gecko 内核被系统回收。\n点下面按钮重新进入。");
            }

            @Override
            public void onFirstComposite(GeckoSession s) {
                listener.onPageFinished();
            }
        });

        session.setPermissionDelegate(new GeckoSession.PermissionDelegate() {
            @Override
            public GeckoResult<Integer> onContentPermissionRequest(
                    GeckoSession s, GeckoSession.PermissionDelegate.ContentPermission permission) {
                return GeckoResult.fromValue(GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY);
            }

            @Override
            public void onMediaPermissionRequest(GeckoSession s, String uri,
                                                 GeckoSession.PermissionDelegate.MediaSource[] video,
                                                 GeckoSession.PermissionDelegate.MediaSource[] audio,
                                                 GeckoSession.PermissionDelegate.MediaCallback callback) {
                callback.grant((String) null, (String) null);
            }

            @Override
            public void onAndroidPermissionsRequest(GeckoSession s, String[] permissions,
                                                   GeckoSession.PermissionDelegate.Callback callback) {
                callback.reject();
            }
        });

        session.setPromptDelegate(new GeckoSession.PromptDelegate() {
            @Override
            public GeckoResult<PromptResponse> onAlertPrompt(GeckoSession s,
                                                             final GeckoSession.PromptDelegate.AlertPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<>();
                String text = prompt.message != null ? prompt.message : prompt.title;
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setMessage(text)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.complete(prompt.dismiss()))
                        .show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onButtonPrompt(GeckoSession s,
                                                              final GeckoSession.PromptDelegate.ButtonPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<>();
                String text = prompt.message != null ? prompt.message : prompt.title;
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setMessage(text)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.complete(
                                prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.POSITIVE)))
                        .setNegativeButton("取消", (d, w) -> result.complete(
                                prompt.confirm(GeckoSession.PromptDelegate.ButtonPrompt.Type.NEGATIVE)))
                        .show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onTextPrompt(GeckoSession s,
                                                            final GeckoSession.PromptDelegate.TextPrompt prompt) {
                final GeckoResult<PromptResponse> result = new GeckoResult<>();
                final EditText input = new EditText(activity);
                input.setText(prompt.defaultValue == null ? "" : prompt.defaultValue);
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setTitle(prompt.title)
                        .setMessage(prompt.message)
                        .setView(input)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.complete(prompt.confirm(input.getText().toString())))
                        .setNegativeButton("取消", (d, w) -> result.complete(prompt.dismiss()))
                        .show();
                return result;
            }

            @Override
            public GeckoResult<PromptResponse> onBeforeUnloadPrompt(GeckoSession s,
                                                                    GeckoSession.PromptDelegate.BeforeUnloadPrompt prompt) {
                return GeckoResult.fromValue(prompt.confirm(AllowOrDeny.ALLOW));
            }

            @Override
            public GeckoResult<PromptResponse> onFilePrompt(GeckoSession s,
                                                            GeckoSession.PromptDelegate.FilePrompt prompt) {
                if (filePromptResult != null) {
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                filePrompt = prompt;
                filePromptResult = new GeckoResult<>();

                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                if (prompt.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE) {
                    intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                }
                if (prompt.mimeTypes != null && prompt.mimeTypes.length > 0
                        && prompt.mimeTypes[0] != null && !"*/*".equals(prompt.mimeTypes[0])) {
                    intent.setType(prompt.mimeTypes[0]);
                    intent.putExtra(Intent.EXTRA_MIME_TYPES, prompt.mimeTypes);
                }
                try {
                    activity.startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE_PROMPT);
                } catch (ActivityNotFoundException e) {
                    GeckoResult<PromptResponse> r = filePromptResult;
                    filePromptResult = null;
                    filePrompt = null;
                    return GeckoResult.fromValue(prompt.dismiss());
                }
                return filePromptResult;
            }
        });

        view = new GeckoView(activity);
        view.setBackgroundColor(Color.BLACK);
        view.setViewBackend(GeckoView.BACKEND_TEXTURE_VIEW);
        view.setSession(session);
    }

    private static synchronized GeckoRuntime runtime(Activity activity) {
        if (sRuntime == null) {
            GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                    .javaScriptEnabled(true)
                    // 远程调试只在 debug 构建开启，release 包不允许 adb 调试页面
                    .remoteDebuggingEnabled(com.zansh.webgal.BuildConfig.DEBUG)
                    .aboutConfigEnabled(false)
                    .consoleOutput(false)
                    .build();
            sRuntime = GeckoRuntime.create(activity.getApplicationContext(), settings);
        }
        return sRuntime;
    }

    /** 释放常驻的 GeckoRuntime（需在主线程调用），下次用模式 B 时会重新初始化 */
    public static synchronized void releaseSharedRuntime() {
        if (sRuntime == null) return;
        try {
            sRuntime.shutdown();
        } catch (Exception e) {
            Log.w(TAG, "shutdown runtime failed", e);
        }
        sRuntime = null;
    }

    public static synchronized boolean isRuntimeInitialized() {
        return sRuntime != null;
    }

    private static boolean isLocal(String uri) {
        String lower = uri.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://127.0.0.1") || lower.startsWith("http://localhost");
    }

    @Override
    public View view() {
        return view;
    }

    @Override
    public void load(String url) {
        if (!destroyed) session.loadUri(url);
    }

    @Override
    public void reload() {
        if (!destroyed) session.reload();
    }

    @Override
    public void stop() {
        if (!destroyed) session.stop();
    }

    @Override
    public boolean canGoBack() {
        return !destroyed && canGoBack;
    }

    @Override
    public void goBack() {
        if (!destroyed) session.goBack();
    }

    @Override
    public void exitFullscreen() {
        if (!destroyed) {
            try {
                session.exitFullScreen();
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onPause() {
        if (!destroyed) session.setActive(false);
    }

    @Override
    public void onResume() {
        if (!destroyed) {
            session.setActive(true);
            view.setVisibility(View.VISIBLE);
        }
    }

    @Override
    public void destroy() {
        destroyed = true;
        try {
            session.close();
        } catch (Exception e) {
            Log.w(TAG, "close session failed", e);
        }
    }

    @Override
    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_FILE_PROMPT) return false;
        GeckoResult<GeckoSession.PromptDelegate.PromptResponse> result = filePromptResult;
        GeckoSession.PromptDelegate.FilePrompt prompt = filePrompt;
        filePromptResult = null;
        filePrompt = null;
        if (result == null || prompt == null) return true;

        if (resultCode == Activity.RESULT_OK && data != null) {
            try {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    Uri[] uris = new Uri[n];
                    for (int i = 0; i < n; i++) uris[i] = data.getClipData().getItemAt(i).getUri();
                    result.complete(prompt.confirm(activity, uris));
                    return true;
                }
                if (data.getData() != null) {
                    result.complete(prompt.confirm(activity, data.getData()));
                    return true;
                }
            } catch (Exception e) {
                Log.w(TAG, "confirm file prompt failed", e);
            }
        }
        result.complete(prompt.dismiss());
        return true;
    }
}
