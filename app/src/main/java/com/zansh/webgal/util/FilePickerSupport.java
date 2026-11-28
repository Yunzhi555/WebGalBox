package com.zansh.webgal.util;

import android.Manifest;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.os.Build;

/**
 * FilePicker 9.x 在 Android 13+ 的 show() 里会检查 READ_MEDIA_*，
 * 拿不到就静默不弹窗。但本应用的实际目录访问靠 MANAGE_EXTERNAL_STORAGE，
 * 并不需要媒体库权限。这里只对该库的检查做兼容：媒体权限视为已授予，
 * 其余权限照常走系统判断。
 */
public final class FilePickerSupport {

    private FilePickerSupport() {
    }

    public static Context context(Context base) {
        if (Build.VERSION.SDK_INT < 33) return base;
        return new ContextWrapper(base) {
            @Override
            public int checkSelfPermission(String permission) {
                if (Manifest.permission.READ_MEDIA_IMAGES.equals(permission)
                        || Manifest.permission.READ_MEDIA_VIDEO.equals(permission)
                        || Manifest.permission.READ_MEDIA_AUDIO.equals(permission)) {
                    return PackageManager.PERMISSION_GRANTED;
                }
                return super.checkSelfPermission(permission);
            }
        };
    }
}
