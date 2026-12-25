# 开发与维护指引

面向「以后要加功能 / 换内核版本」的自己。先看请求链路，再看代码地图，最后按场景抄步骤。

## 一次游戏启动发生了什么

1. 首页点游戏 → `GameActivity` 读取 `Game.rootPath/entryPath`。
2. `GameActivity` 用 `Game.port` 启 `GameServer`（绑定 `127.0.0.1`，端口被占用时向上找下一个可用端口）。
3. 按 `EnginePrefs` 选内核：`WebViewEngine` 或 `GeckoEngine` 加载 `http://127.0.0.1:<port>/<entryPath>`。
4. `GameServer` 返回 HTML 时在 `<head>` 后注入 `/__tr/inject.js`。
5. `inject.js` 同步拉 `/__tr/state` 恢复 `localStorage`，再拉 `/__tr/dict.json` 应用汉化，并每 3 秒轮询 `/__tr/version`。
6. 游戏运行中每 10 秒 / 切后台 / 页面隐藏时，`inject.js` 把 `localStorage` 快照 POST 回 `/__tr/state`，服务端写入 `filesDir/saves/<gameId>.json`。

## 代码地图

| 文件 | 职责 | 改动注意 |
|---|---|---|
| `app/src/main/java/com/zansh/webgal/ui/MainActivity.java` | 游戏库、添加游戏、搜索已添加游戏、菜单、导出 | 添加游戏入口、权限检查都在这里 |
| `.../ui/GamePickerActivity.java` | 添加游戏的文件选择页（目录浏览 + 递归搜索，返回根目录与入口） | 目录必须是游戏根（根下含 `index.html`）或直接选中入口 html |
| `.../ui/GameActivity.java` | 双内核容器、启动本地服务、菜单（切内核/自检/导出） | 启动顺序：服务 → 内核；`onPause` 通知内核 |
| `.../ui/KernelActivity.java` | 模式切换、WebView 版本展示与更新入口、Gecko 版本检查 | 只做检查与跳转，不做内核热替换 |
| `.../ui/PackActivity.java` | 单个游戏的汉化包导入/启停/删除/改名 | 必须带 `EXTRA_GAME_ID`；导入走 `PackStore.importPack(gameId, ...)` |
| `.../ui/FileToolsActivity.java` | 路径式文件工具（搜索/新建/删除等） | 依赖 `MANAGE_EXTERNAL_STORAGE` |
| `.../web/GameEngine.java` | 内核抽象（load / 前进后退 / 全屏回调 / 生命周期） | 新内核从这里接入 |
| `.../web/WebViewEngine.java` | 模式 A：系统 Chromium WebView | 需要 `WebView.setWebContentsDebuggingEnabled` 时在这里加 |
| `.../web/GeckoEngine.java` | 模式 B：GeckoView，含权限/全屏/文件选择委托 | 升级 GeckoView 后优先回归这里 |
| `.../http/GameServer.java` | 本地 HTTP：MIME、Range/206、HTML 注入、`/__tr/*` 内部接口 | 任何响应头/注入改动都要两内核各测一遍 |
| `.../data/GameStore.java` | 游戏库 JSON、固定端口分配 | 端口算法改动会让老库 origin 变化，慎改 |
| `.../data/StateStore.java` | 存档镜像读写、导出 | 文件命名与 `gameId` 绑定，不能随意改 |
| `.../data/PackStore.java` | 导入归一化、按游戏分目录存储（`tr/<gameId>/`）、合并下发 | 入口 `normalizeAndWrite()`；旧版全局 `tr/index.json` 会在构造时迁移到最近玩过的游戏 |
| `.../data/EnginePrefs.java` | 内核模式偏好 | 默认模式 = 系统 WebView |
| `.../util/FilePickerSupport.java` | Android 13+ 媒体权限检查的 Context 包装 | FilePicker 9.2.5 在 13+ 需要它 |
| `app/src/main/assets/tr/inject.js` | 存档恢复/同步、DOM + Canvas 汉化、RPG Maker 对白预翻译、词典轮询 | 不要引入依赖客户端 JS 求值的能力；对白必须在引擎换行前翻译 |
| `app/src/main/assets/selftest.html` | 自检页（Range、存档接口、音视频 seek、全屏） | 改服务端接口后同步更新这里 |
| `app/src/main/res/values/colors.xml` | 主题语义色（背景/卡片/描边/强调色） | 品牌色只改这一处 + 图标 |
| `app/src/main/res/drawable-nodpi/ic_launcher_art.png` | 启动图标（自适应图标背景层） | 见下方「换图标」 |

## 场景 1：升级自带 GeckoView

最短路径（只改 2 个文件 + 版本号）：

1. `app/build.gradle`
   - `implementation 'org.mozilla.geckoview:geckoview:<新版本>'`
   - `buildConfigField "String", "GECKOVIEW_VERSION", '"<新版本>"'`
   - `versionCode +1`、`versionName` 升级
2. 编译 release → 用**同一签名**覆盖安装到旧版之上。
3. 回归：模式 B 加载、存档恢复、音视频拖动、全屏、`/__tr/selftest`；再切回模式 A 确认存档互通。

注意：

- 只打 `arm64-v8a`（`splits.abi`），不要同时配 `ndk.abiFilters`，会报错。
- `packaging.jniLibs.useLegacyPackaging = true` 与清单 `extractNativeLibs="true"` 是 GeckoView 正常启动的前提。
- Mozilla 仓库在 `settings.gradle` 的 `maven.mozilla.org`，不要删。
- 首次换版本会重新下载约 262 MB，构建时间明显变长。
- **不要**在 App 里做「热替换内核」；升级方式只有覆盖安装。

## 场景 2：跟进系统 WebView

不需要改代码。`KernelActivity` 已提供版本展示和跳转系统 WebView 更新/安装的入口（`market://` 与设置页）。若要调整引导文案或判定阈值，改 `KernelActivity` 即可。

## 场景 3：加一个功能入口

1. 布局：`res/layout/activity_main.xml` 底部按钮区（现有 `btnAdd/btnPacks/btnKernel/btnTools`）。
2. 事件：`MainActivity` 里对应 `setOnClickListener`。
3. 新页面：新建 `ui/XxxActivity.java` + `res/layout/activity_xxx.xml`，并在 `AndroidManifest.xml` 注册（`exported="false"`，加 `configChanges`）。
4. 需要持久化的数据放 `data/`，用 `filesDir` 下的 json，参照 `GameStore` 的「临时文件 + rename」写法。

## 场景 4：改汉化

- 注入点：`GameServer.injectHtml()` 决定插到 `<head>` / `<html>` / 文档开头；`INJECT_TAG` 是脚本地址。
- 词典接口：`GameServer.serveInternal()` 里的 `/__tr/inject.js`、`/__tr/dict.json`、`/__tr/version`。
- 匹配与替换：`assets/tr/inject.js`，注意 `SKIP_TAGS`、`ATTR_NAMES`、Canvas hook 三处；新逻辑必须容错（词典缺失、页面无 `<head>`、iframe）。
- 导入归一化：`PackStore.normalizeAndWrite()` 负责结构识别（数组 / 包装数组 / 键值字典 / 字段别名）与 UTF-8 BOM、UTF-16 解码；`writeEntry()` 只负责 flags 映射。语法错误报「json 解析失败」，结构合法但无可映射条目时报「未识别的翻译格式」并带顶层类型与键名。
- MTool 字段：`PackStore.writeEntry()` 负责 `regex`/`case_sensitive` → flags 的映射；长句优先由前端按长度排序实现。
- 每个游戏独立：存储为 `filesDir/tr/<gameId>/index.json`、`<packId>.jsonl`、`combined.json`；`/__tr/dict.json` 只读当前 `GameServer` 对应 `gameId` 的那份。新增读写入口时必须带 `gameId`，不要退回全局目录。
- 入口：首页「汉化库」在多个游戏时先弹窗选游戏（`MainActivity.chooseGameForPacks()`）；游戏内菜单直接带当前 `gameId` 打开。
- 本地服务鉴权：`GameServer` 构造时生成随机 token，`GameActivity.loadGame()` 把 `?__wgb=<token>` 拼进入口 URL；首次 HTML 响应下发 HttpOnly + SameSite=Strict Cookie，之后所有请求（含 `/__tr/*` 和静态资源）都要带 Cookie，Host 必须是 `127.0.0.1:<port>`。新增入口或内部接口不需要额外处理，但不要自行删除这层校验，也不要恢复 `Access-Control-Allow-Origin`。
- 原则：只改显示层，绝不修改游戏文件或存档键值；两内核共用同一套注入。

## 场景 5：改存档

- 落盘：`StateStore.write()`（临时文件 + rename），上限 16 MB。
- 接口：`GameServer.serveState()`，`GET` 读、`POST` 写，校验 JSON 合法性。
- 前端同步：`inject.js` 的 `restoreState()` / `snapshotState()` 与触发时机（首载、10 秒定时、`visibilitychange`、`pagehide`）。
- 导出：`StateStore.exportTo()` + `GameActivity` 的「导出存档备份」。
- 桌面 save/ 导入：`GameServer.buildSaveIndex()` 提供 `/__tr/saves`（引擎、`gameId`、文件列表、指纹），`inject.js` 的 `importSaveFolder()` 写入；MZ 用 localforage 写 `rmmzsave.<gameId>.<slot>` 后重载一次，MV 同步写 `localStorage["RPG <slot>"]`。改动需分别用 MV / MZ 游戏回归。
- 雷区：不要改 `filesDir/saves/<gameId>.json` 的命名与 `gameId` 来源，否则老玩家存档找不到；不要引入依赖 `applicationId` 变化的存储路径。

## 场景 6：端口

`GameStore.suggestPort()`：`8800 + hash(rootPath|entryPath) % 180`。已入库游戏的 `port` 写在 `games.json` 里，之后不会被重算——这是存档 origin 稳定的关键。改算法只影响新添加的游戏。

## 场景 7：换图标 / 改主题

- 图标：`drawable-nodpi/ic_launcher_art.png` 是自适应图标的背景层（`mipmap-anydpi-v26/ic_launcher.xml`，前景透明）。生成方式：把原始方图裁掉白边，再以 1.16 倍居中裁切（去掉白色圆角），输出 512×512。原始设计图在 `docs/branding/app-icon-source.png`。
- 主题：只改 `values/colors.xml` 的语义色（`bg/surface/surface_alt/stroke/accent/...`），`themes.xml` 与各 drawable 都引用它们。
- 应用名：`values/strings.xml` 的 `app_name`；首页大标题在 `activity_main.xml`。
- 若改 `applicationId`：等于换应用，`filesDir` 不继承、存档全丢。除非明确要放弃旧存档，否则不要动。

## 调试

```bash
adb install -r app/build/outputs/apk/release/app-arm64-v8a-release.apk
adb logcat -s GameServer StateStore GameStore GeckoEngine WebViewEngine
```

- 自检页：应用内「菜单 → 内核自检」，或游戏运行时访问 `/__tr/selftest`。
- 存档验证：游戏内计数 → 退出 → `adb shell run-as com.zansh.webgal ls files/saves`（debug 包）。
- 覆盖安装验证：先玩到某个进度，`adb install -r` 新包，再进游戏看进度是否一致。

## 发布前检查

- [ ] `versionCode` 已递增，`versionName` 与产物一致
- [ ] 使用固定项目签名 `keystore/webgalbox-release.jks`（不入库；`keystore.properties`、`local.properties` 也不在仓库内）
- [ ] `./gradlew :app:assembleRelease` 通过，产物仅含 `lib/arm64-v8a/`
- [ ] README 的验收清单在真机上过一遍
