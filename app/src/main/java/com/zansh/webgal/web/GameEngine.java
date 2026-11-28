package com.zansh.webgal.web;

import android.content.Intent;
import android.view.View;

/**
 * 双内核统一接口。
 *
 * 两种内核能力必须等价：加载、回退、暂停恢复、全屏、文件选择、外链处理。
 * 汉化注入与存档同步都不走这个接口，而是由服务端注入的脚本完成。
 */
public interface GameEngine {

    interface Listener {
        void onPageStarted();

        void onPageFinished();

        void onError(String message);

        /** 全屏状态变化（用于隐藏/恢复系统栏） */
        void onFullscreen(boolean fullscreen);

        /** 需要外部浏览器/应用打开 */
        void onExternalUrl(String url);
    }

    View view();

    void load(String url);

    void reload();

    void stop();

    boolean canGoBack();

    void goBack();

    /** 退出网页全屏（视频全屏时按返回键） */
    void exitFullscreen();

    void onPause();

    void onResume();

    void destroy();

    /** 转发 Activity 结果（网页文件选择等），返回是否消费 */
    boolean onActivityResult(int requestCode, int resultCode, Intent data);
}
