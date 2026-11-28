# 第三方组件与协议

本项目自身代码未附开源许可证；如需公开分发，请先补充 `LICENSE`。以下组件随 APK 分发或参与构建，使用时请遵守各自协议。

## 运行时依赖

| 组件 | 版本 | 用途 | 协议 | 上游 |
|---|---|---|---|---|
| GeckoView | `128.0.20240725162350` | 模式 B 的内置浏览器内核 | Mozilla Public License 2.0 (MPL-2.0) | https://wiki.mozilla.org/GeckoView |
| AndroidX AppCompat | 1.7.0 | Activity/Dialog 兼容层、主题 | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| AndroidX Core | 1.13.1 | 基础兼容工具 | Apache License 2.0 | https://developer.android.com/jetpack/androidx |
| FilePicker | 9.2.5 (`io.github.tutorialsandroid:filepicker`) | 路径式文件/目录选择 | Apache License 2.0（POM 声明） | https://github.com/TutorialsAndroid/FilePicker |

- GeckoView 以 Maven 依赖形式引入（`maven.mozilla.org`），原生库 `libxul.so` 打进 APK。按其协议要求，分发时需保留 Mozilla 的许可声明；MPL 2.0 全文见 https://www.mozilla.org/MPL/2.0/ 。
- AndroidX 与 FilePicker 的 Apache 2.0 全文见 https://www.apache.org/licenses/LICENSE-2.0 。
- FilePicker 9.2.5 是为兼容 `compileSdk 34` 选定的版本（10.x 要求更高的 compileSdk）。

## 构建工具

| 工具 | 版本 | 协议 |
|---|---|---|
| Gradle Wrapper | 8.7 | Apache License 2.0 |
| Android Gradle Plugin | 8.5.2 | Apache License 2.0 |

## 兼容性说明（不随包分发）

- **MTool 翻译 json**：本应用只是读取其导出格式中的 `src` / `dst` / `regex` / `case_sensitive` 字段，不包含 MTool 的代码或资源。
- **游戏本体**：不包含、不修改、不再分发任何游戏文件；应用只读取用户选择的本地目录。
