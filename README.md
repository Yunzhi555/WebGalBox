# WebGalBox

把手机里**已解压的网页 Galgame 文件夹**直接跑起来的 Android 应用。

- 双内核：A = 系统 Chromium WebView（Android System WebView），B = 随包分发的 GeckoView（版本固定）
- 本地 HTTP 托管：每个游戏一个固定 `127.0.0.1` 端口，`localStorage` 的 origin 稳定
- 本地服务只监听回环地址，每次启动生成一次性 token（入口 URL 换取 HttpOnly Cookie）；无 Cookie 的请求一律 403，且不发送任何 CORS 头
- 存档落在应用私有目录，换内核、覆盖安装 APK 都还在，可导出备份
- 汉化由本地服务在 HTML `<head>` 注入脚本完成，两种内核表现一致，游戏文件零改动
- 只做显示层替换：不改游戏逻辑、不写回游戏目录

当前版本：`2.2.8`（versionCode 13），`applicationId com.zansh.webgal`，仅 `arm64-v8a`，`minSdk 26`。

## 定位与边界

**做什么**

- 运行手机上已解压的、以 `index.html` 为入口的网页 Gal（RPG Maker MV/MZ 导出、TyranoScript 网页版、自研 HTML 视觉小说等）
- 用内置的文件选择页指定游戏目录或直接选中入口 html，选择页支持在当前目录递归搜索文件夹 / html；游戏本体不复制、不修改
- 导入 MTool 格式的翻译 json，叠加、启停、热切换；**每个游戏一份独立汉化库**，互不干扰

**不做什么**

- 不碰 `exe` / `app.asar` / Winlator / 模拟器 / 打包工具，不做 Windows 游戏兼容层
- 不修改游戏文件，不破解、不整合游戏资源
- 不联网下载游戏，不做云存档；存档只在本机应用私有目录与应用内导出
- 不提供 x86 / armeabi-v7a 构建

## 双内核

| | 模式 A | 模式 B |
|---|---|---|
| 内核 | 系统 WebView（Android System WebView，本身即 Chromium） | 自带 GeckoView `128.0.20240725162350` |
| 升级方式 | 跟随系统 WebView 更新；应用内提供检查/引导入口 | **只能覆盖安装携带新 GeckoView 的 APK** |
| 体积 | 不增加 APK 体积 | APK 约 76 MB（单 ABI） |
| 选择 | 首页「内核 / 更新」内切换，对每个游戏全局生效 | 同左 |

硬约束（改代码时别破坏）：

1. 两种模式必须在**同一个 `applicationId`、同一签名**下分发。拆成两个包名会得到两个 `filesDir`，覆盖安装时存档全部丢失。
2. 自带内核不做 App 内热替换，也不提供假的「立即更新」按钮；升级 = 安装新版 APK。
3. 汉化注入走服务端 HTML 改写，不依赖任何客户端的 JS 求值 API，保证两内核等价。

## 存档机制

| 内容 | 位置 |
|---|---|
| 游戏库 | `filesDir/games.json`（每条含 `rootPath`、`entryPath`、固定 `port`） |
| 存档镜像 | `filesDir/saves/<gameId>.json`，内含 `{"t": 时间戳, "ls": {localStorage 键值}}` |
| 读取/写入 | `GET/POST http://127.0.0.1:<port>/__tr/state`（需入口会话 Cookie） |

- 端口按 `rootPath + entryPath` 的哈希固定到 `8800–8979`，库内自动避让冲突；同一游戏每次都是同一 origin，`localStorage` 才认得出旧档。
- `inject.js` 在页面 `<head>` 最先同步拉取一次存档，早于游戏脚本启动；之后每 10 秒、`visibilitychange`、`pagehide` 时把 `localStorage` 快照 POST 回服务端，写盘采用临时文件 + rename。
- 切后台由内核生命周期触发落盘；覆盖安装 APK 不清 `filesDir`，所以升级内核后存档仍在。
- 应用内可导出该游戏的存档 JSON 备份。
- 桌面存档导入：把桌面版的 `save/` 直接放进游戏目录，启动时自动写进引擎真正使用的存储：
  - MV：`fileN.rpgsave` / `global.rpgsave` → `localStorage["RPG fileN"]` / `["RPG global"]`，同步完成，不重载
  - MZ：`fileN.rmmzsave` / `global.rmmzsave` → localforage 键 `rmmzsave.<gameId>.fileN`（`gameId` 取自 `data/System.json`），写入后自动重载一次
  用「文件名 + 大小 + 修改时间」做指纹：替换文件后下次启动重新导入；文件没变时不会覆盖游戏内新存的进度。
- 已知限制：MZ 的存档在 IndexedDB，应用内镜像（`filesDir/saves`）仍只覆盖 `localStorage`，MZ 存档切到 Gecko 内核不会自动跟随。
- TyranoScript 桌面版兼容（实验开关，默认关闭，位于首页「内核 / 更新」或游戏内菜单）：仅对 `/data/system/config.tjs` 的响应把 `configSave = file` 改写为 `webstorage_compress`（不修改磁盘文件），避免旧版 Tyrano 在无 Node `fs` 的浏览器环境中报「存档功能不可用」并清空存储。开启后重新进入游戏生效。

## 汉化机制

- `GameServer` 只对 HTML 响应做注入：在 `<head>` 后插入 `<script src="/__tr/inject.js"></script>`；没有 `<head>` 时退回 `<html>` 或文档开头。文件本身不落盘修改。
- `inject.js` 拉取 `/__tr/dict.json`（合并后的词典），替换 DOM 文本、`title/placeholder/alt/aria-label` 等属性，并 hook Canvas 的 `fillText / strokeText / measureText`，覆盖把对白画进 canvas 的引擎。
- 匹配前做 Unicode 规范化（全角/半角、组合假名、`～`/`〜` 统一）；片段替换只对纯 ASCII 原文启用，避免日文短词在长句里被误替换。
- 人物对白在引擎层预翻译：RPG Maker MV/MZ 会先按窗口宽度换行（甚至逐字）再绘制，逐行文本匹配不到整句。脚本挂钩 `Window_Message.startMessage` / `Game_Message.allText` / `Bitmap.drawText`，在换行前把 `$gameMessage` 的整句台词、选项与说话人名替换掉，让引擎按中文重新换行；`\C[]`、`\N[]` 等转义码原样保留，`\.`、`\!`、`\|` 等单字符控制码也能正确分段。词典对含换行/连续空格的原文额外登记规范化别名，句子被拆行也能命中。
- 每个文本节点记录首次原文，关闭汉化可完整还原；`/__tr/version` 每 3 秒轮询一次，改词典无需重启页面。
- 汉化库按游戏隔离：`filesDir/tr/<gameId>/` 下各自存 `index.json`、`<packId>.jsonl`、`combined.json`；游戏的本地服务只下发自己那一份，导入、启停、删除都只影响当前游戏。旧版全局字典（`tr/index.json`）在升级后会自动归到最近玩过的那个游戏。
- 词典来源是 MTool 导出的翻译 json：字段 `src` / `dst` / `regex` / `case_sensitive`。导入时规范化为 JSONL（`["src","dst",flags]`，bit0 = regex，bit1 = 大小写不敏感），多份叠加按导入顺序后者覆盖前者，长句优先匹配。
- 导入会自动归一化：条目数组、`{data/translations/entries...:[...]}` 任意包装数组、`{"原文":"译文"}` 键值字典；字段别名 `original/text/ja/source` → `src`，`translated/zh/target` → `dst`；容忍 UTF-8 BOM、UTF-16 与首尾空白。运行时字典始终是统一的 `src/dst` 结构。
- 只做显示层替换：不改游戏本体、不替换存档中的键值、不改游戏资源。
- TyranoScript v5 对白逐字渲染成多个 `<span class="char">`，匹配按文本块进行（`.current_span` / `.chara_name_area` / `.backlog_text` 整块翻译），匹配前去 KAG 标签与 HTML 实体，原文含标记时额外登记去标记别名；该优化全局生效，不依赖 Tyrano 兼容开关。

## 运行日志

- 应用内「菜单 → 运行日志」可查看、一键复制或导出为 TXT（`ACTION_CREATE_DOCUMENT`，文件名 `WebGalBox-日志-<游戏名>-<时间>.txt`）。
- 内容包含：启动参数（游戏/入口/内核/端口/兼容开关）、本地服务启动与端口、字典加载条数、引擎探测（`configSave`、`version`、`projectID`）、翻译统计（检查文本/写入译文/分组/未匹配样例）以及页面脚本错误；日志由 `inject.js` 通过 `/__tr/log` 上报到 `DiagLog`（进程内环形缓冲，最多保留若干千行）。

## 目录结构

```
app/src/main/java/com/zansh/webgal/
├── ui/          MainActivity（游戏库/添加/搜索/菜单）
│                GamePickerActivity（带搜索的文件选择页）
│                GameActivity（双内核容器、菜单、自检、导出）
│                KernelActivity（模式切换、WebView 版本与更新入口）
│                PackActivity（汉化包管理）、FileToolsActivity（文件工具）
├── web/         GameEngine（抽象）、WebViewEngine（模式 A）、GeckoEngine（模式 B）
├── http/        GameServer（本地 HTTP：MIME/Range/注入/存档接口）、Mime
├── data/        GameStore、StateStore、PackStore、EnginePrefs
├── model/       Game、Pack
└── util/        FileOps、FilePickerSupport

app/src/main/assets/
├── tr/inject.js        注入脚本（存档同步 + 显示层汉化 + 词典版本轮询）
└── selftest.html       内核自检页（Range / 存档接口 / 音频视频 seek / 全屏）

app/src/main/res/       紫色主题、图标（drawable-nodpi/ic_launcher_art.png 为自适应图标背景层）
docs/                   开发与维护文档、第三方组件说明
```

## 构建

环境：JDK 17、Gradle 8.7（wrapper）、AGP 8.5.2、`compileSdk 34`、`minSdk 26`、`targetSdk 34`。

```bash
# 首次构建会下载 GeckoView（约 262 MB）
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

- 产物：`app/build/outputs/apk/release/app-arm64-v8a-release.apk`（splits 单 ABI，文件名自带 `arm64-v8a`）
- `local.properties` 里的 `sdk.dir` 由本机生成，不入库
- release 固定使用项目签名 `keystore/webgalbox-release.jks`（不入库，构建前放到该路径；证书 SHA-256 `f93619962857be4cdd6faabf7e5f57a4892445c5e6d5e65edd84fab1c5315782`），保证不同机器构建的包签名一致、可直接覆盖安装
- 仓库不提交 APK 二进制（GeckoView 版本约 76 MB）；小体积「系统 WebView 备份包」（约 2.7 MB）以 Release 附件发布：https://github.com/Yunzhi555/WebGalBox/releases

## 升级自带内核

1. 修改 `app/build.gradle`：`org.mozilla.geckoview:geckoview:<新版本>`，并同步 `buildConfigField "GECKOVIEW_VERSION"`。
2. 提升 `versionCode` / `versionName`。
3. 编译 release，**用同一签名**覆盖安装到旧版本之上。
4. 打开游戏确认存档仍在（所有存档都在 `filesDir`，未清数据即继承）。

版本固定是刻意设计：内核随包分发，玩家看到的行为可复现；不做运行时热替换。

## 验收清单

- [ ] 覆盖安装新版 APK 后，打开游戏存档还在
- [ ] 在 A/B 间切换内核并重开游戏，存档还在（两个方向都测）
- [ ] 导入新词典后不重启页面，3–5 秒内生效；关闭汉化可还原原文
- [ ] Gecko 模式下音频/视频可拖动（Range 206）、全屏可进入退出
- [ ] 系统 WebView 模式同样通过 `/__tr/selftest` 自检
- [ ] 添加游戏的选择页能进入文件夹、直接选中入口 html，并能按名称搜索文件夹 / html
- [ ] 首页「搜索」只过滤已添加的游戏名，点击结果能打开游戏
- [ ] APK 仅含 `lib/arm64-v8a/`，无其他 ABI

## 文档

- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)：分层、启动时序、安全模型、存储布局、汉化管线
- [docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)：加功能、换内核版本该动哪些文件
- [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md)：开源组件与协议标注
