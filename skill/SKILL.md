---
name: pocketmini-dev
description: 给「口袋小程序 PocketMini」开发、推送、调试手机小程序：写 mini.json / index.html / app.js，用 CLI 或 MCP 推到 Android 手机并启动，读日志和截图排错。用户提到 PocketMini、口袋小程序、给手机推小程序、小程序宿主、写个手机小程序时使用。
---

# 口袋小程序开发

PocketMini 是 Android 手机上的小程序宿主：一个 APK 里跑三个 WebView（启动台 / 小程序界面 / 隐藏的 JS 运行时），
自带 HTTP + MCP 服务（默认 `8790`），电脑上的 CLI 或 agent 可以把小程序推进去并启动。

## 0. 先确认宿主在线

```bash
node tools/miniapp-cli.mjs status --host <手机IP>     # 版本 / 端口 / 当前运行
```

- 手机 IP 看 App 右上角胶囊（点一下复制），默认端口 8790，之后顺延。
- 电脑和手机同一个 Wi-Fi；在手机本机的 proot 里可直接用 `127.0.0.1:8790`。
- 连不上：App 被系统回收了（没有前台服务，后台一段时间会被杀），重新打开「口袋小程序」即可；
  端口变了就用 `status` 查实际值。

## 1. 小程序就是一个目录

```
myapp/
├── mini.json     # 清单（必需）
├── index.html    # 界面（入口）
├── app.js        # 后端逻辑
└── icon.svg      # 图标，svg/png/webp 都行
```

`mini.json`：

```json
{
  "id": "myapp",                  // [a-z0-9][a-z0-9._-]{0,40}
  "name": "我的小程序",
  "version": "1.0.0",
  "entry": "index.html",
  "backend": "app.js",
  "icon": "icon.svg",
  "description": "一句话介绍"
}
```

安装时宿主会把 `_bridge.js` 自动放进小程序目录，**不要自己带这个文件**。

## 2. 两层结构（最重要的一点）

| 层 | 跑在哪 | 有什么 | 没有什么 |
| --- | --- | --- | --- |
| 界面层 `index.html` | 可见 WebView | 完整 DOM/CSS，`window.mini` | 没有后端闭包、没有 fs |
| 后端层 `app.js` | 隐藏 WebView（1px，不可见） | V8 + `mini`/`console`/`require`/`fetch`/定时器 | **没有 DOM**（`document`/`window` 里的 UI 能力不可用） |

两层只通过消息通信，消息信封是 `{ type, data }`。

### 回调签名（踩过的坑）

```js
mini.on("ping", function (data, msg) {        // 推荐：按类型注册
  // data 是信封里的 data；msg 是完整 { type, data }
});

mini.onMessage(function (data, msg) {         // 收所有消息
  // 注意：第一个参数已经是 data，不是 { type, data }
});
```

**错误写法**（会看起来「后端没反应」）：

```js
mini.onMessage(function (d) {
  if (d.type === "ping") { ... }   // d 是 { text: "..." }，没有 type，永远不成立
});
```

需要按类型分支就用 `mini.on("ping", ...)`。

### 界面层 API（`window.mini`，来自 `_bridge.js`）

| API | 说明 |
| --- | --- |
| `mini.id` / `mini.manifest` | 小程序 id 与清单 |
| `mini.send(type, data)` | 发给后端 |
| `mini.on(type, fn)` | 按类型收后端消息 |
| `mini.onMessage(fn)` | 收全部（含未注册类型） |
| `mini.ready()` | 界面就绪，宿主把进度推到 100% |
| `mini.close()` | 关闭小程序回启动台 |
| `mini.kv.get(k, def)` / `mini.kv.set(k, v)` | 原生键值存储 |
| `mini.toast(msg)` / `mini.log(...)` | 原生提示 / 宿主日志 |

### 后端层（`app.js`）

与界面层同名同义的 `mini.*`，另外：

| API | 说明 |
| --- | --- |
| `mini.booted()` / `mini.ready()` | 声明后端启动完成（宿主据此载入界面） |
| `mini.fetch(url, opts)` | 原生代理 HTTP，绕过 CORS，返回 Promise |
| `require("fs")` | `readFile/writeFile/exists/readdir/unlink`，同步 |
| `require("storage")` | `get/set/del`，落在 `apps/<id>/.data/` |
| `require("http")` | `{ fetch }` |
| `require("path")` | `{ join }` |
| `require("./x")` | 加载本小程序目录里的 `x.js` 或 `lib/x.js` |

文件路径被原生层用 canonical path 限制在 `apps/<id>/` 里，`..` 会被拒绝。

## 3. 启动时序（进度条对应的阶段）

| 进度 | 阶段 | 谁触发 |
| --- | --- | --- |
| 4% | 读取清单 | 原生 |
| 12% | 启动 JS 运行时 | `runtime.html` 开始加载 |
| 30% | 运行时就绪 | 运行时 `onPageFinished` |
| 55% | 后端已启动 | `app.js` 执行完 / `mini.booted()` |
| 62% | 加载界面 | `entry` 开始加载 |
| 88% | 界面已渲染 | 界面 `onPageFinished` |
| 100% | 就绪 | `mini.ready()`，或 700 ms 兜底 |

后端 9 秒内没 `booted()` 会进错误态，回启动台。所以 `app.js` 顶层不要做长耗时同步操作。

## 3.5 系统能力（两层都能调，全部 Promise）

```js
// 传感器
const { sensors } = await mini.sensors.list();
const w = mini.sensors.watch("accelerometer", (d) => {
  if (d.event === "started") return;             // {sensor, delayMs}
  console.log(d.x, d.y, d.z, d.t);               // ~90ms 一次
});
w.stop();                                        // 不 stop 会一直耗电

// 相机（系统相机，会离开小程序界面）
const photo = await mini.camera.take();          // {path, bytes, url}
img.src = photo.url;                             // content:// 直接可显示

// 文件
const f = await mini.file.pick({ mime: "image/*" });   // 复制进 media/
await mini.file.save({ name: "导出.json", text: JSON.stringify(data) }); // 系统「另存为」
await mini.file.share(f.path, { title: "分享" });
mini.file.url(f.path);                                  // 同步拿 content://

// 通知（13+ 自动申请权限）
await mini.notify({ title: "标题", body: "正文" });

// 共享存储（/sdcard）
await mini.storage.status();                     // {granted, sdk, root, allFiles}
await mini.storage.request();                    // ≤29 弹权限；≥30 跳「所有文件访问」设置
await mini.storage.write("/sdcard/Download/a.txt", { text: "hi" });
const b64 = (await mini.storage.read("/sdcard/Download/a.txt")).base64;

// 二进制上传（multipart），普通 JSON 用 mini.fetch 就够了
await mini.upload(mini.host + "/api/echo", { file: photo.path, field: "photo", fields: { from: "app" } });
```

后端层另有 `fs.readBase64(path)` / `fs.writeBase64(path, b64)`。

系统能力的坑：

| 现象 | 原因 / 处理 |
| --- | --- |
| `Error: 用户取消` | 相机/选文件/另存被取消，属于正常分支，用 `catch` 处理 |
| `storage` 一直 `granted:false` | Android 11+ 必须用户到设置里打开「所有文件访问」，`request()` 只是跳过去，回来要重新 `status()` |
| 通知发不出来 | Android 13+ 拒绝了 `POST_NOTIFICATIONS`，`notify` 会 reject |
| 图片显示不出来 | 用 `mini.file.url(path)` 的返回值当 `src`，不要拼 `file://` |
| 传感器回调太密 | 已节流到 ~90ms；还嫌快就在回调里自己丢帧 |
| 上传 404/500 | 检查 `mini.host`（宿主地址）和字段名 `field` |

## 3.6 SQLite 与隔离

```js
// 后端层（同步 API，出错抛异常）
const db = mini.db.open("data/app.db");                 // 只能在自己 apps/<id>/ 里
db.exec("CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY, v TEXT)");
const r = db.exec("INSERT INTO t(v) VALUES(?)", ["hi"]); // {changes, lastId}
const rows = db.query("SELECT * FROM t WHERE id > ?", [0]);
db.tables();                                            // ["t"]
db.close();

// 只读打开已有的库（比如从 storage 拷进来的）
const ro = mini.db.open("data/imported.db", { readOnly: true });
```

```js
const fs = require("fs");
fs.mkdir("data"); fs.writeFile("data/a.txt","hi"); fs.append("data/a.txt","!");
fs.stat("data/a.txt"); fs.copy("data/a.txt","data/b.txt");
fs.rename("data/b.txt","data/c.txt"); fs.readdir("data");
fs.readBase64("data/x.bin"); fs.writeBase64("data/x.bin", b64);
```

隔离规则（写代码时可以直接依赖）：

- 文件/数据库路径都必须在 `apps/<id>/` 内，`..`、绝对路径、软链接越界一律报错；
- 数据库句柄记着自己属于哪个小程序，别的 app 拿到句柄也用不了；
- 关闭小程序时宿主自动关掉所有 db 会话和传感器；
- 查询最多 5000 行、单字段 64KB，BLOB 以 base64 返回；
- `mini.storage` 是共享存储，**不隔离**，只在用户授权后可用。

坑：

| 现象 | 原因 / 处理 |
| --- | --- |
| `数据库不存在` | 只读打开不存在的文件会报这个；先用写模式建库 |
| 查到 `null` | SQL NULL 会变成 JS `null`，不是 `undefined` |
| 数字参数变字符串 | `query` 走 `rawQuery(String[])`，SQLite 按列亲和性转换；要精确类型就写进 SQL 或改表结构 |
| 想查系统里的库 | 先 `mini.storage`/`file.pick` 把文件拷进 `apps/<id>/`，再 `mini.db.open` |

## 3.7 多页面与返回

```js
mini.navigate("about.html");   // 本小程序内的相对路径
mini.back();                   // 返回上一页，栈空则回启动台
mini.canBack();                // true/false
mini.fullscreen(true);         // 隐藏宿主顶栏（false 再显示）
```

- 顶栏的 `‹` 与系统返回键等价：宿主自己维护页面栈，栈深 > 1 就退一页，否则关掉小程序；
- `<a href>`、`location.href` 也会入栈（onPageStarted 记的），不用额外处理；
- 不要指望 `WebView.canGoBack()`：0.5.2 起改用自己的栈，`about:blank` 之类不会混进来；
- 每个页面都要引 `_bridge.js`（`<script src="_bridge.js"></script>`），否则没有 `window.mini`；
- `mini.json` 里 `"fullscreen": true` 可以默认全屏；
- 宿主顶栏占 48dp，页面顶部不用再留安全区。

坑：页面里用相对路径（`./about.html` 或 `about.html` 都行），不要用 `file://` 绝对路径，会被越界校验拒掉。

## 4. 开发回路

```bash
# 1) 推送（覆盖安装同 id）
node tools/miniapp-cli.mjs deploy ./myapp --host 192.168.1.5

# 2) 启动
node tools/miniapp-cli.mjs launch myapp --host 192.168.1.5

# 3) 看日志（宿主 + 两层 console 都在里面）
node tools/miniapp-cli.mjs logs --limit 40 --host 192.168.1.5

# 4) 截图确认真的渲染出来了
node tools/miniapp-cli.mjs shot -o screen.png --host 192.168.1.5
```

手机端也直接暴露 HTTP（同样的东西）：

```bash
curl -s http://<ip>:8790/api/apps
curl -s -X POST http://<ip>:8790/api/apps/myapp/launch
curl -s "http://<ip>:8790/api/logs?limit=50"
```

## 4.5 导入导出与管理

- 手机界面：右上角「导入」选 `.pmpkg`；长按小程序 → 详情（版本 / 体积 / 文件数）+ 打开 / 导出 / 删除（两步确认）。
- 电脑：

```bash
node tools/miniapp-cli.mjs export hello -o hello.pmpkg --host <ip>
node tools/miniapp-cli.mjs import hello.pmpkg --host <ip>
```

- `.pmpkg` 就是 zip，根目录放 `mini.json`；导出不含 `data/`、`media/`、`_bridge.js`；
- 导入覆盖同 `id`；允许包内套一层目录；解压后上限 96MB；
- 也可以用 HTTP 直接传：`GET /api/apps/{id}/export`、`POST /api/apps/import`（body 是 zip 字节）。

## 5. 调试技巧

- **先在两层都打日志**：界面 `MiniNative.log("INFO","...")`、后端 `console.log(...)`，都会出现在 `/api/logs`，
  比肉眼猜界面状态快得多。
- **探针法**：怀疑消息没到后端时，在 `app.js` 里包一层 `window.__miniMsg` 记录原始报文：

  ```js
  var orig = window.__miniMsg;
  window.__miniMsg = function (raw) { mini.log("raw=" + raw); orig && orig(raw); };
  ```
- **界面没反应**：先看 `shot`，再看日志里有没有 `Uncaught`；页面里 `mini` 是 `undefined` 通常是没引 `_bridge.js`。
- **启动卡在某个阶段**：对照第 3 节的表。卡在 12%（启动 JS 运行时）说明运行时页没加载完，
  这时宿主会自己超时报错，不用干等。
- **重复点同一个图标**：0.1.2 起，运行中再启动别的小程序会先关闭再启动，不会互相打断。

## 6. 常见坑

| 现象 | 原因 / 处理 |
| --- | --- |
| 后端收不到消息 | 用 `onMessage` 却判断 `d.type`；改用 `mini.on("type", fn)` |
| 界面白屏 | `index.html` 没引 `_bridge.js`，或入口文件名和 `entry` 不一致 |
| 图标不显示 | `icon` 路径不对，或文件 >512 KB |
| `[hidden]` 无效 | 自定义 CSS 的 `display` 覆盖了 `hidden`；加 `[hidden]{display:none!important}` |
| 端口连不上 | App 被系统杀掉；重新打开 App，重新 `status`（端口可能顺延） |
| 推送 30 秒才返回 | 偶发，重试即可；正常 <300 ms |
| 文件读写失败 | 路径必须在 `apps/<id>/` 内，不能用 `../` |
| 请求跨域失败 | 界面层没有 fetch；需要网络就走后端 `mini.fetch` |
| 系统 API 报 `用户取消` | 正常分支，catch 掉即可 |

## 7. 提交前检查

1. `node --check` 过一遍所有 `.js`；
2. `deploy` → `launch` → `logs` 无 ERROR → `shot` 画面正确；
3. 退出再进一次，确认持久化（`storage`/`kv`）符合预期；
4. 点「返回」能回启动台，不残留遮罩。

## 8. 给 agent 的 MCP

```bash
node tools/miniapp-mcp.mjs --host 192.168.1.5     # stdio MCP 桥
```

工具：`list_miniapps`、`install_miniapp`、`launch_miniapp`、`remove_miniapp`、`get_logs`、`screenshot`、`host_status`。
`install_miniapp` 的 `files` 是「相对路径 → 内容」，`encoding: "base64"` 可传二进制。

## 9. 模板

参考 [references/template/](references/template/)：最小可运行的 `mini.json` + `index.html` + `app.js` + `icon.svg`。
复制走，改 `id`/`name` 就能 deploy。

协议细节见项目里的 `docs/PROTOCOL.md`。
