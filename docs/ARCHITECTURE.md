# 架构说明

WebGalBox 是一个纯本地 Android 应用：把手机里的网页 Galgame 目录通过本机 HTTP 服务映射出来，再用双内核之一加载，并在页面里注入汉化脚本。没有服务端、不联网、不上传任何数据。

## 总览

```mermaid
flowchart TD
    A[MainActivity 游戏库] -->|添加游戏| P[GamePickerActivity 目录选择/搜索]
    A -->|打开游戏| B[GameActivity]
    K[KernelActivity 内核设置] --> B
    C[PackActivity 汉化库] --> A
    T[FileToolsActivity 文件工具]

    B --> S[GameServer 127.0.0.1 随机端口]
    B --> W[WebViewEngine 系统 WebView]
    B --> X[GeckoEngine 自带 GeckoView]
    W --> S
    X --> S

    S --> F[(游戏目录 /sdcard)]
    S --> D[(filesDir 应用数据)]
    S -->|注入 inject.js| W
    S -->|注入 inject.js| X
```

## 分层与职责

| 层 | 包 | 主要类 | 职责 |
|---|---|---|---|
| UI | `ui` | `MainActivity`、`GameActivity`、`KernelActivity`、`PackActivity`、`FileToolsActivity`、`GamePickerActivity` | 游戏库、启动游戏、内核切换、汉化库管理、文件工具、目录浏览与搜索 |
| 内核抽象 | `web` | `GameEngine`、`WebViewEngine`、`GeckoEngine` | 统一的 load / 生命周期 / 文件选择 / 全屏；两种内核各自实现 |
| 本地服务 | `http` | `GameServer`、`Mime` | 静态文件、Range、HTML 注入、汉化字典、存档镜像接口 |
| 数据 | `data` | `GameStore`、`PackStore`、`StateStore`、`EnginePrefs` | 游戏库、按游戏独立的汉化库、localStorage 存档镜像、内核偏好 |
| 模型 | `model` | `Game`、`Pack` | 纯数据对象 |
| 工具 | `util` | `FileOps`、`FilePickerSupport` | 入口查找、路径处理、相对路径、权限桥接 |

## 一次游戏启动

```mermaid
sequenceDiagram
    participant U as 用户
    participant GA as GameActivity
    participant GS as GameServer
    participant E as WebView / Gecko
    participant J as inject.js

    U->>GA: 点击游戏
    GA->>GS: new GameServer(root, packs, state) 并 start
    GS-->>GA: 127.0.0.1:随机端口 + 一次性 token
    GA->>E: load /index.html?__wgb=<token>
    E->>GS: GET /index.html（Host 校验）
    GS-->>E: HTML + Set-Cookie: wgb_session=<token>
    E->>E: 执行注入的 /__tr/inject.js
    J->>GS: GET /__tr/state（同步恢复存档）
    J->>GS: GET /__tr/saves（桌面 save/ 导入）
    J->>GS: GET /__tr/dict.json（汉化字典）
    J->>E: 挂钩 DOM / Canvas / RPG Maker 引擎
    E->>GS: 加载 data/、img/、audio/ 等子资源（带 Cookie）
```

## 安全模型

- 服务只绑定 `127.0.0.1`，每个进程生成随机 16 字节 token；入口 URL 带 `?__wgb=<token>`，首次 HTML 响应下发 `Set-Cookie: wgb_session=<token>; Path=/; HttpOnly; SameSite=Strict`，之后所有请求必须带 Cookie。
- 校验 `Host` 必须为 `127.0.0.1:<port>` 或 `localhost:<port>`；POST 校验 `Origin`。
- 不返回任何 CORS 头，外部网页无法读取本地服务。
- `inject.js` 在页面顶部用 `history.replaceState` 去掉地址栏里的 token。
- WebView 调试仅在 debug 构建开启；Gecko 远程调试同样仅 debug 构建开启。

## 存储布局

| 路径 | 内容 |
|---|---|
| `filesDir/games.json` | 游戏库（名称、根目录、入口、最后打开时间） |
| `filesDir/saves/<gameId>.json` | 该游戏 `localStorage` 的镜像快照（上限 16 MB，写入走 `.tmp` 再替换） |
| `filesDir/tr/<gameId>/index.json` | 该游戏的汉化包索引 |
| `filesDir/tr/<gameId>/<packId>.jsonl` | 单个汉化包（`src` / `dst` / `regex` / `case_sensitive`） |
| `filesDir/tr/<gameId>/combined.json` | 合并后的字典，供 `/__tr/dict.json` 读取 |

游戏本体始终留在原目录，不复制、不改写。

## 汉化管线

1. `PackStore` 按游戏 ID 隔离汉化包，合并成 `combined.json`；字典版本变化时 `inject.js` 轮询 `/__tr/version` 自动重载。
2. `inject.js` 在 `<head>` 最前面同步恢复 `localStorage`，并导入桌面版 `save/`（MV 写 `RPG fileN`，MZ 写 localforage）。
3. 显示层替换有三条路径：
   - DOM 文本节点与少量属性（`title`、`placeholder` 等）；
   - Canvas `fillText` / `strokeText` / `measureText`（整句匹配）；
   - RPG Maker 引擎钩子：`Window_Message.startMessage`、`Game_Message.allText`、`Bitmap.drawText`，在换行前整句翻译，再让引擎按中文重新换行。
4. 匹配前做 Unicode 规范化（NFKC、`～`/`〜`、全角/半角、组合假名）；片段替换只对纯 ASCII 原文启用，避免日文短词误替换。
5. 转义码（`\C[1]`、`\N[1]`、`\.`、`\!`、`\|` 等）分段保留；控制码夹在句中时去掉后整句匹配，再把控制码放回译文。

## 双内核

| 项 | 模式 A：系统 WebView | 模式 B：自带 GeckoView |
|---|---|---|
| 来源 | 设备自带 Android System WebView | 编译期打包 `geckoview:128` |
| 升级方式 | 随系统 / 应用商店更新 | 覆盖安装携带新内核的 APK |
| ABI | 跟随系统 | 仅 `arm64-v8a` |
| 内存 | 随游戏页创建、退出即释放 | `GeckoRuntime` 常驻；可在「内核 / 更新」里手动释放 |
| 已知限制 | — | 个别游戏可能提示 “Your browser does not allow to read local files.”，此时改用模式 A |

两种内核走同一套 HTTP 服务、注入脚本与存档镜像，行为一致。`GeckoRuntime` 以静态单例复用；`releaseSharedRuntime()` 会 `shutdown()` 并置空，下次使用模式 B 时重新初始化。

## 安装包拆分

- `WebGalBox-vX.Y.Z.apk`：完整包，含 GeckoView 原生库与 `assets/omni.ja`。
- `WebGalBox-webview-vX.Y.Z.apk`：从完整包中删除 `lib/*` 与 `assets/omni.ja` 后重新签名，只保留模式 A，体积约 4.6 MB。

两者 `applicationId`、签名一致，可互相覆盖安装；覆盖安装保留 `filesDir` 数据（游戏库、汉化库、存档镜像）。
