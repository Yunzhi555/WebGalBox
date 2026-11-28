# 当前 release 构建未开启 minify（minifyEnabled false）。
# 这里预置开启混淆时的保留规则：直接打开 minify 后 GeckoView 会因 JNI/反射回调被裁剪而崩溃。

# GeckoView / Mozilla 组件使用 JNI 与反射
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }
-dontwarn org.mozilla.**

# FilePicker 通过反射实例化适配器与模型
-keep class com.developer.filepicker.** { *; }
