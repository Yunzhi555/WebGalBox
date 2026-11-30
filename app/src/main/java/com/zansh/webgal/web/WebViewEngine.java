package com.zansh.webgal.web;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.appcompat.app.AlertDialog;

import com.zansh.webgal.R;

import java.util.Locale;

/**
 * 模式 A：系统 WebView（Android System WebView，Chromium 内核）。
 */
public class WebViewEngine implements GameEngine {

    private static final String TAG = "WebViewEngine";
    private static final int REQ_FILE_CHOOSER = 3001;

    private final Activity activity;
    private final FrameLayout fullscreenHost;
    private final Listener listener;

    private WebView webView;
    private boolean dead;
    private boolean destroyed;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> fileCallback;

    public WebViewEngine(Activity activity, FrameLayout fullscreenHost, Listener listener) {
        this.activity = activity;
        this.fullscreenHost = fullscreenHost;
        this.listener = listener;
        create();
    }

    private void create() {
        if (com.zansh.webgal.BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
        webView = new WebView(activity);
        webView.setBackgroundColor(Color.BLACK);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setLongClickable(false);
        webView.setHapticFeedbackEnabled(false);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setSupportMultipleWindows(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setDefaultTextEncodingName("UTF-8");
        s.setTextZoom(100);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                listener.onPageStarted();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                listener.onPageFinished();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    String desc = error.getDescription() == null ? "" : error.getDescription().toString();
                    listener.onError("游戏页面加载失败\n" + desc);
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                            android.webkit.WebResourceResponse errorResponse) {
                if (request.isForMainFrame() && errorResponse.getStatusCode() >= 400) {
                    listener.onError("无法打开游戏入口页面（HTTP " + errorResponse.getStatusCode() + "）\n"
                            + "入口文件可能已被移动，请回首页重新指定入口 html。");
                }
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                dead = true;
                if (view != null) {
                    ViewGroup parent = (ViewGroup) view.getParent();
                    if (parent != null) parent.removeView(view);
                    view.destroy();
                }
                webView = null;
                listener.onError("游戏渲染进程异常退出（可能是内存不足）。\n点下面按钮重新进入。");
                return true;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                if (fullscreenHost != null) {
                    fullscreenHost.removeAllViews();
                    fullscreenHost.addView(view, new FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                    fullscreenHost.setVisibility(View.VISIBLE);
                }
                if (webView != null) webView.setVisibility(View.INVISIBLE);
                listener.onFullscreen(true);
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                if (fullscreenHost != null) {
                    fullscreenHost.removeAllViews();
                    fullscreenHost.setVisibility(View.GONE);
                }
                customView = null;
                if (webView != null) webView.setVisibility(View.VISIBLE);
                customViewCallback = null;
                listener.onFullscreen(false);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                try {
                    activity.startActivityForResult(Intent.createChooser(intent, "选择文件"), REQ_FILE_CHOOSER);
                } catch (ActivityNotFoundException e) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, final android.webkit.JsResult result) {
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setMessage(message)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, final android.webkit.JsResult result) {
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setMessage(message)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue,
                                      final android.webkit.JsPromptResult result) {
                final android.widget.EditText input = new android.widget.EditText(activity);
                input.setText(defaultValue == null ? "" : defaultValue);
                new AlertDialog.Builder(activity, R.style.DialogDark)
                        .setMessage(message)
                        .setView(input)
                        .setCancelable(false)
                        .setPositiveButton("确定", (d, w) -> result.confirm(input.getText().toString()))
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .show();
                return true;
            }
        });
    }

    @Override
    public View view() {
        return webView;
    }

    @Override
    public void load(String url) {
        if (webView != null && !dead) webView.loadUrl(url);
    }

    @Override
    public void reload() {
        if (webView != null && !dead) webView.reload();
    }

    @Override
    public void stop() {
        if (webView != null && !dead) webView.stopLoading();
    }

    @Override
    public boolean canGoBack() {
        return webView != null && !dead && webView.canGoBack();
    }

    @Override
    public void goBack() {
        if (webView != null && !dead) webView.goBack();
    }

    @Override
    public void exitFullscreen() {
        if (customView != null && customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
        }
    }

    @Override
    public void onPause() {
        if (customView != null && customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
        }
        if (webView != null && !dead) {
            // 只用于暂停媒体，不参与汉化/存档逻辑
            webView.evaluateJavascript("(function(){try{var m=document.querySelectorAll('audio,video');" +
                    "for(var i=0;i<m.length;i++){try{m[i].pause()}catch(e){}}}catch(e){}})();", null);
            webView.onPause();
        }
    }

    @Override
    public void onResume() {
        if (webView != null && !dead) webView.onResume();
    }

    @Override
    public void destroy() {
        destroyed = true;
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) parent.removeView(webView);
            webView.stopLoading();
            webView.loadUrl("about:blank");
            webView.clearHistory();
            webView.removeAllViews();
            webView.destroy();
            webView = null;
        }
    }

    @Override
    public boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode != REQ_FILE_CHOOSER) return false;
        if (fileCallback != null) {
            Uri[] result = null;
            if (resultCode == Activity.RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    result = new Uri[n];
                    for (int i = 0; i < n; i++) result[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(result);
            fileCallback = null;
        }
        return true;
    }

    private boolean handleUrl(Uri uri) {
        String scheme = uri.getScheme();
        if (scheme == null) return false;
        scheme = scheme.toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) || "https".equals(scheme)) {
            String host = uri.getHost();
            if ("127.0.0.1".equals(host) || "localhost".equals(host)) return false;
            listener.onExternalUrl(uri.toString());
            return true;
        }
        if ("file".equals(scheme)) return true;
        if ("about".equals(scheme) || "javascript".equals(scheme)
                || "data".equals(scheme) || "blob".equals(scheme)) {
            return false;
        }
        listener.onExternalUrl(uri.toString());
        return true;
    }
}
