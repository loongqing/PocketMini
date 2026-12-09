# 口袋小程序 · PocketMini

> Android 手机上的小程序宿主。一个 91 KB 的 APK：大图标启动台 + 双 WebView 容器 + 自带 MCP 服务。
> 直接下载：[dist/PocketMini-v0.5.2.apk](dist/PocketMini-v0.5.2.apk)

<p>
  <img src="docs/screenshots/launcher.png" width="240" alt="启动台">
  <img src="docs/screenshots/detail.png" width="240" alt="详情面板">
  <img src="docs/screenshots/progress.png" width="240" alt="启动进度">
</p>

Android 手机上的**小程序宿主**：打开 App 看到一排大图标，点开就能跑一个小程序，启动过程有进度条；
电脑上的 agent 可以通过 **MCP** 或 HTTP 直接把小程序推到手机上并启动。

```
┌────────────────────────── 手机 App（一个 APK，纯 Java，91 KB）──────────────────────────┐
│  启动台 WebView            小程序界面 WebView            隐藏 JS 运行时 WebView          │
│  shell/index.html   消息    apps/<id>/index.html   消息    runtime.js + apps/<id>/app.js  │
│  大图标 / 进度条     ◄────  (DOM，随便写 HTML)     ────►  (V8，node 风格 shim，无 DOM)   │
│         │                        │                              │                        │
│         └────────────► 原生消息总线 + 沙箱文件系统 + 日志环 ◄────┘                        │
│                                   │                                                   │
│                        HTTP / MCP 服务  0.0.0.0:8790                                  │
└───────────────────────────────────┼───────────────────────────────────────────────────┘
                                    │ Wi-Fi
                       电脑：miniapp-cli / miniapp-mcp(stdio) / 任意 agent
```

## 为什么是这套方案

- **不引入 QuickJS / Node 二进制**：Android WebView 自带 V8，直接用第二个隐藏 WebView 当后端容器。
  APK 只有 91 KB，冷启动快，跨机型稳定。
- **前端就是 WebView**：小程序界面是普通 HTML/CSS/JS，不需要学新框架。
- **两层隔离**：界面层拿不到后端闭包，后端层拿不到 DOM，只能通过消息通信——这就是最小可用的"容器"。
- **一个 HTTP 服务搞定推送**：不需要数据线、adb、扫码。

## 已经实现

| 能力 | 状态 |
| --- | --- |
| 大图标 + 名称的启动台，长按删除 | ✅ |
| 点开小程序 → 真实进度（读清单 / 起运行时 / 跑后端 / 载界面 / 就绪） | ✅ |
| 双容器：界面 WebView + 隐藏 JS 运行时（V8） | ✅ |
| 小程序后端 API：`mini.send/onMessage`、`fs`、`storage`、`fetch`、`require`、`setInterval` | ✅ |
| 本地 SQLite：`mini.db.open/query/exec/tables`，只读打开，句柄绑定小程序 | ✅ |
| 文件系统：`fs.stat/mkdir/rename/copy/append/readBase64/writeBase64` | ✅ |
| 小程序隔离：独立目录、路径越界拦截、跨 app 句柄拒绝、退出即回收 | ✅ |
| 系统能力：传感器、拍照、选文件、另存为、分享、通知、共享存储、multipart 上传 | ✅ |
| 每个小程序独立目录 + 键值存储 + 路径越界拦截 | ✅ |
| 自带 HTTP 服务（默认 8790）与 **MCP**（`POST /mcp`，JSON-RPC） | ✅ |
| 电脑 CLI：`status/list/deploy/launch/rm/logs/shot` | ✅ |
| MCP stdio 桥，给 Claude Desktop 之类的 agent 直接用 | ✅ |
| 截图接口（agent 可以确认画面真的渲染出来了） | ✅ |
| 内置五个示例：`hello`、`counter`、`system`、`notes`（SQLite）、`pages`（多页面） | ✅ |
| 小程序导入导出（`.pmpkg`）、长按详情、体积统计、两步删除 | ✅ |
| 多页面跳转、宿主顶栏返回（与系统返回一致）、全屏开关 | ✅ |
| iOS / 后台常驻 / 签名校验 | ❌ 未做 |

## 构建

依赖：JDK 17、`aapt`、Android SDK 的 `build-tools`（d8 / apksigner）与 `platforms/android-30/android.jar`。
**不需要 Gradle、Android Studio、Kotlin**，手机上（proot Ubuntu）也能直接出包。

```bash
bash build.sh          # -> build/PocketMini.apk
```

脚本做的事：`aapt` 编资源 → `javac` 编 Java(11) → `d8` 转 dex → 合并 → `apksigner` 签名。
首次构建会自动生成 `build/pocketmini.jks`（口令 `pocketmini`），**这是调试签名，别用于发布**。

安装：把 `build/PocketMini.apk` 拷到手机点安装（Android 8.0+）。

## 用起来

1. 打开「口袋小程序」，右上角胶囊显示 `http://192.168.x.x:8790`，点一下复制。
2. 点一个大图标，看进度条走完，就进入小程序。
3. 返回键回启动台；长按图标看详情（版本、体积、文件数），可打开 / 导出 / 删除（两次确认）。
4. 右上角「导入」可以选一个 `.pmpkg` 包安装。

### 电脑推送 / 启动

```bash
node tools/miniapp-cli.mjs status --host 192.168.1.5
node tools/miniapp-cli.mjs deploy ./examples/hello --host 192.168.1.5
node tools/miniapp-cli.mjs launch hello --host 192.168.1.5
node tools/miniapp-cli.mjs logs --limit 30 --host 192.168.1.5
node tools/miniapp-cli.mjs shot -o screen.png --host 192.168.1.5
```

`deploy` 会把整个目录（含 `mini.json`）打包成 JSON 推过去，覆盖安装同 id 的小程序。

### 给 agent 用（MCP）

stdio 桥：

```bash
node tools/miniapp-mcp.mjs --host 192.168.1.5
```

Claude Desktop / Codex 配置：

```json
{
  "mcpServers": {
    "pocketmini": {
      "command": "node",
      "args": ["/绝对路径/pocketmini/tools/miniapp-mcp.mjs", "--host", "192.168.1.5"]
    }
  }
}
```

工具：`list_miniapps`、`install_miniapp`、`launch_miniapp`、`remove_miniapp`、`get_logs`、`screenshot`、`host_status`。
手机端也直接暴露 `POST /mcp`（JSON-RPC 2.0，streamable-http 的请求/响应模式）。

### 直接 HTTP

```bash
curl -s http://192.168.1.5:8790/api/status
curl -s http://192.168.1.5:8790/api/apps
curl -s -X POST http://192.168.1.5:8790/api/apps/hello/launch
```

## 写一个小程序

```
myapp/
├── mini.json      # 清单
├── index.html     # 界面（必须引用 _bridge.js）
├── app.js         # 后端逻辑
└── icon.svg       # 图标（svg/png 都行）
```

`mini.json`：

```json
{
  "id": "myapp",
  "name": "我的小程序",
  "version": "1.0.0",
  "entry": "index.html",
  "backend": "app.js",
  "icon": "icon.svg",
  "description": "一句话介绍"
}
```

界面层（`index.html`）：

```html
<script src="_bridge.js"></script>
<script>
  mini.onMessage(function (data) { /* 后端发来的 */ });
  mini.send("hi", { at: Date.now() });   // 发给后端
  mini.ready();                          // 告诉宿主：可以了
</script>
```

后端层（`app.js`，跑在隐藏 WebView 里，没有 DOM）：

```js
var fs = require("fs");
mini.onMessage(function (data) {
  if (data.type === "hi") mini.send("hello", { ok: true, text: fs.readFile("mini.json").length });
});
```

后端可用：`console`、`setTimeout/setInterval`、`require("fs"|"storage"|"http"|"path")`、`fetch`、`mini.fetch`。

SQLite 与文件（后端层，同步 API）：

```js
const db = mini.db.open("data/notes.db");
db.exec("CREATE TABLE IF NOT EXISTS notes (id INTEGER PRIMARY KEY, text TEXT)");
db.exec("INSERT INTO notes(text) VALUES(?)", ["第一条"]);
db.query("SELECT * FROM notes ORDER BY id DESC LIMIT 20");   // [{id, text}]
db.tables(); db.close();

const fs = require("fs");
fs.mkdir("data");
fs.append("data/log.txt", "hi\n");
fs.stat("data/log.txt"); fs.copy("data/log.txt", "data/a.txt");
```

数据只在自己的 `apps/<id>/` 里；路径越界、跨小程序拿句柄都会被拒。

系统能力（界面层和后端层都有，全部是 Promise）：

```js
const list = await mini.sensors.list();                 // 有哪些传感器
const w = mini.sensors.watch("accelerometer", d => {    // 持续读数，~90ms
  if (d.event === "data") console.log(d.x, d.y, d.z);
});
w.stop();

const photo = await mini.camera.take();                 // { path, bytes, url }
img.src = photo.url;                                    // content:// 可直接显示

const f = await mini.file.pick({ mime: "image/*" });    // 系统文件选择器
await mini.file.save({ name: "导出.png", path: f.path });// 系统「另存为」
await mini.file.share(f.path);                          // 分享面板

await mini.notify({ title: "标题", body: "正文" });      // 13+ 自动申请通知权限

await mini.storage.request();                           // 共享存储权限（11+ 跳设置页）
await mini.storage.write("/sdcard/Download/a.txt", { text: "hi" });

await mini.upload(mini.host + "/api/echo", { file: photo.path, field: "photo" });
```
文件读写只能发生在自己的 `apps/<id>/` 目录里（原生层做 canonical path 校验）。

`_bridge.js` 不用自己写：安装时宿主会自动放进去。

更细的协议见 [docs/PROTOCOL.md](docs/PROTOCOL.md)。

## 目录结构

```
pocketmini/
├── build.sh                     # 无 Gradle 构建脚本
├── app/
│   ├── AndroidManifest.xml
│   ├── res/                     # 主题、自适应图标
│   ├── java/dev/pocketmini/host/
│   │   ├── HostActivity.java    # 三 WebView、启动流程、进度、桥
│   │   ├── AppStore.java        # 安装/卸载/清单/沙箱文件/KV
│   │   ├── MiniHttp.java        # 自带 HTTP/1.1 服务器
│   │   ├── Api.java             # REST 路由
│   │   ├── Mcp.java             # MCP JSON-RPC
│   │   ├── Logs.java            # 日志环
│   │   └── Net.java             # 局域网 IP
│   └── assets/
│       ├── shell/               # 启动台（网格 + 进度 + 删除）
│       ├── runtime/             # 后端 JS 容器 shim
│       └── bridge/_bridge.js    # 界面层 mini API
├── examples/hello, counter      # 同时作为内置示例打包进 APK
├── skill/SKILL.md               # 开发 skill（含模板，可放进 ~/.dsh/skills）
├── tools/miniapp-cli.mjs        # 电脑推送 CLI
├── tools/miniapp-mcp.mjs        # MCP stdio 桥
└── docs/PROTOCOL.md
```

## 视觉

界面按 [endfield-ui](https://github.com/icaruszezen/endfield-ui)（MIT，icaruszezen）的「工业编辑风」重做：
烟黑底、信号黄、切角与角括号、mono 标签、细密的测绘痕迹。只借用了设计语言与令牌取值，
没有引入 React/Tailwind，样式全部落在 `app/assets/shell/style.css`（手写 CSS，约 380 行）。

动效照它的令牌来：50 / 200 / 300 / 400 / 600ms，只用 `ease`、`ease-in-out`、`ease-out`、`linear`，不过冲；
入场一次性（标题擦入、细线拉开、卡片错 24ms 升起、启动面板扫一道信号线），日常交互只换颜色；
`prefers-reduced-motion` 下全部停在终态。

写小程序时想和宿主同一个风格：`skill/references/endfield.css` 是一份可以直接引的小样式表（令牌 + 切角 + 角括号 + 楔形页签 + 细线）。

## 开发与测试

```bash
bash build.sh            # 出 APK（不需要 Gradle）
npm i                    # 只装测试用的 jsdom
npm run test:shell       # 启动台的回归测试：长按 / 详情 / 导出 / 两步删除
```

启动台是纯 JS，改完 `launcher.js` 可以先跑 `npm run test:shell` 再装到手机，省一次重装。

## 页面与返回

- 小程序可以有多页，`<a href>`、`location.href`、`mini.navigate()` 都会进宿主自己维护的页面栈；
- 顶栏 `‹` 和系统返回键等价：栈深 > 1 就退一页，否则关闭小程序回启动台；
- `mini.json` 里 `"fullscreen": true` 默认不显示顶栏，运行时也能 `mini.fullscreen(true/false)`；
- 页面栈最多 50 层，避免死循环跳转。

## 开发 skill

`skill/` 里是一份可直接加载的 agent skill（`SKILL.md` + `references/template/` 最小模板）：
讲清楚两层 API、回调签名、启动时序、排错套路和常见坑。复制到 `~/.dsh/skills/pocketmini-dev/` 即可生效。

## 安全边界（重要）

- HTTP/MCP **没有鉴权**，只适合可信局域网。不要把端口暴露到公网。
- 小程序能读写自己目录、能发网络请求；申请「共享存储」后能读写 `/sdcard` 下的用户文件，请只装可信小程序。
- 相机 / 选文件 / 另存都经过系统界面，用户可随时取消。
- 调试签名，正式分发前请换成自己的密钥。

## 下一步可以加

- 把 JS 运行时换成 QuickJS（`quickjs-android`）以获得更硬的隔离和更小的内存占用；
- 小程序签名校验 + 安装确认弹窗；
- 前台服务让 MCP 在后台常驻；
- 多实例 / 分屏；iOS 版（WKWebView 双容器同理）。
