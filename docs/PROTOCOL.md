# 协议

## 1. 小程序包

```
mini.json  index.html  app.js  icon.svg  ...任意静态资源
```

### mini.json

| 字段 | 类型 | 默认 | 说明 |
| --- | --- | --- | --- |
| `id` | string | 目录名 | `[a-z0-9][a-z0-9._-]{0,40}`，安装时小写化 |
| `name` | string | id | 启动台显示的名字 |
| `version` | string | `1.0.0` | 显示用，不做版本比较 |
| `entry` | string | `index.html` | 界面入口 |
| `backend` | string | `app.js` | 后端入口（宿主固定读 `app.js`，此字段目前只做展示） |
| `icon` | string | `icon.svg` | 相对路径，支持 svg/png/jpg/webp，≤512 KB |
| `description` | string | `""` | 介绍 |
| `builtin` | bool | false | 内置示例标记 |

安装时宿主会把 `mini.json` 规范化后写回，并补上 `_bridge.js`。

## 2. 界面层 API（`window.mini`，来自 `_bridge.js`）

| API | 说明 |
| --- | --- |
| `mini.id` | 小程序 id |
| `mini.manifest` | `mini.json` 解析后的对象 |
| `mini.send(type, data)` | 发给后端 |
| `mini.on(type, fn)` | 监听后端某类消息 |
| `mini.onMessage(fn)` | 监听后端所有消息，回调 `(data, msg)` |
| `mini.ready()` | 告诉宿主界面就绪（用于把进度推到 100%） |
| `mini.close()` | 关闭小程序，回启动台 |
| `mini.kv.get(k, def)` / `mini.kv.set(k, v)` | 原生键值存储（`apps/<id>/data/kv.json`） |
| `mini.toast(msg)` | 原生 Toast |
| `mini.log(...)` | 写进宿主日志 |

## 3. 后端层 API（`app.js`，隐藏 WebView）

`mini` 的对象形状与界面层一致，另外多出：

| API | 说明 |
| --- | --- |
| `mini.booted()` / `mini.ready()` | 声明后端启动完成（宿主据此推进度、载界面） |
| `mini.fetch(url, opts)` | 原生代理的 HTTP（绕过 CORS） |
| `require("fs")` | `readFile/writeFile/exists/readdir/unlink`（同步，限制在 `apps/<id>/`） |
| `require("storage")` | `get/set/del`，落在 `apps/<id>/.data/` |
| `require("http")` | `{ fetch }` |
| `require("path")` | `{ join }` |
| `require("./x")` | 加载 `apps/<id>/x.js` 或 `lib/x.js` |

运行时**没有 DOM**，`document`/`window` 里的 UI 能力都不可用；`console.*` 会写进宿主日志环。

### 消息格式

```json
{ "type": "ping", "data": { "text": "hi" } }
```

- 界面 → 后端：`mini.send` → 原生 → `rtWeb.__miniMsg` → 后端 `mini.onMessage`
- 后端 → 界面：`mini.send` → 原生 → `appWeb.__miniMsg` → 界面 `mini.onMessage`

没有请求 id 或 RPC 语义，需要请求/响应就自己带 `type` 约定。


## 3.5 系统能力（两层都有）

全部返回 Promise（成功 resolve，失败或用户取消 reject，`err.message` 是原因）。

| API | 返回 | 说明 |
| --- | --- | --- |
| `mini.sensors.list()` | `{sensors:[{type,name,vendor}]}` | 设备支持的传感器 |
| `mini.sensors.watch(type, cb)` | `{stop()}` | 持续回调，约 90ms 一次；关闭小程序自动停 |
| `mini.camera.take()` | `{path,bytes,url,mime}` | 调系统相机；`url` 是 content://，可直接给 `<img>` |
| `mini.file.pick({mime})` | `{path,name,bytes,url,mime}` | 系统文件选择器，文件复制进 `media/` |
| `mini.file.save({name, base64\|text\|path})` | `{uri,name,bytes}` | 系统「另存为」，由用户挑位置 |
| `mini.file.share(path,{mime,title})` | `{ok}` | 系统分享面板 |
| `mini.file.url(path)` | `string` | 同步返回 content:// 地址 |
| `mini.notify({title,body,id?})` | `{ok,id}` | 系统通知；13+ 自动申请权限，频道 `miniapp` |
| `mini.storage.status()` | `{granted,sdk,root,allFiles}` | 共享存储权限状态 |
| `mini.storage.request()` | `{granted,...}` | ≤29 弹运行时权限；≥30 打开「所有文件访问」设置页并返回 `needSettings` |
| `mini.storage.list(dir)` | `{path,items:[{name,path,dir,size,mtime}]}` | 只允许共享存储根目录内 |
| `mini.storage.read(path)` | `{path,size,base64}` | 单文件 ≤64MB |
| `mini.storage.write(path,{base64\|text})` | `{path,bytes}` | 自动建父目录 |
| `mini.storage.remove(path)` / `mkdir(path)` | `{ok,...}` | 文件/空目录 |
| `mini.upload(url,{file,field,name,mime,fields})` | `{status,body,ok}` | multipart POST，单文件 ≤64MB |
| `mini.host` | `string` | 宿主地址，如 `http://127.0.0.1:8790` |

后端层另有 `fs.readBase64(path)` / `fs.writeBase64(path, b64)` 处理二进制。

`sensors.watch` 的回调收到：

```json
{ "event": "started", "type": "accelerometer", "sensor": "...", "delayMs": 90 }
{ "event": "data", "values": [0.1, 9.7, 0.3], "x": 0.1, "y": 9.7, "z": 0.3, "value": 0.1, "t": 123456 }
```

相机 / 选文件 / 另存为会离开小程序界面进入系统界面，取消时 reject `Error("用户取消")`。

## 3.6 SQLite 与文件系统（后端层为主，界面层也能开库）

```js
const db = mini.db.open("data/notes.db");            // 相对路径，必须在 apps/<id>/ 里
db.exec("CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY, v TEXT)");
db.exec("INSERT INTO t(v) VALUES(?)", ["hi"]);       // -> {changes, lastId}
const rows = db.query("SELECT * FROM t WHERE id > ?", [0]);   // -> [{id,v}, ...]
db.tables();                                          // ["t"]
db.close();
mini.db.open("data/notes.db", { readOnly: true });    // 只读打开
```

```js
const fs = require("fs");
fs.mkdir("data");
fs.writeFile("data/a.txt", "hello");
fs.append("data/a.txt", " world");
fs.stat("data/a.txt");            // {path,name,dir,size,mtime}
fs.copy("data/a.txt", "data/b.txt");
fs.rename("data/b.txt", "data/c.txt");
fs.readdir("data");               // [{name,dir,size}]
fs.readBase64("data/pic.png");    // 二进制
fs.writeBase64("data/pic.png", b64);
fs.unlink("data/a.txt");
```

### 隔离规则

| 规则 | 实现 |
| --- | --- |
| 每个小程序一个目录 | `files/apps/<id>/`，KV 在 `data/kv.json`，库/媒体都在里面 |
| 路径不能越界 | 原生 `resolve()` 做 canonical path 校验，`..`、绝对路径、符号链接全部拒绝 |
| 数据库句柄绑定小程序 | 会话记录 `appId`，别的 app 拿到句柄也会被拒（"这个数据库不属于当前小程序"） |
| 退出即回收 | 关闭小程序时关闭所有 db 会话、停止传感器监听 |
| 资源上限 | 查询最多 5000 行，单文本字段 64KB，BLOB 以 base64 返回 |

共享存储（`mini.storage`）是**跨小程序**的，属于用户主动授权的公共区域，不在隔离范围内。

## 3.7 页面导航与顶栏

小程序可以有多个 HTML 页面。小程序运行时，宿主顶部会显示一条 48dp 的返回栏（`‹` + 名称）。

| API | 说明 |
| --- | --- |
| `mini.navigate(path)` | 跳到本小程序内的另一个页面（相对路径，越界会被拒） |
| `mini.back()` | 返回上一页；栈空则关闭小程序回启动台 |
| `mini.canBack()` | 当前是否还能返回 |
| `mini.fullscreen(true / false)` | 隐藏 / 显示宿主顶栏 |

`mini.json` 加 `"fullscreen": true` 可以让这个小程序默认不显示顶栏。

行为约定：

- 宿主**自己维护页面栈**（最多 50 层），不依赖 WebView 历史——`about:blank`、上一个打开过的页面都不会混进来；
- 顶栏的 `‹` 和系统返回键走同一套逻辑：栈深 > 1 就弹栈并加载上一页，否则关闭小程序回启动台；
- `<a href>`、`location.href`、`mini.navigate` 都会入栈（`onPageStarted` 里按 URL 去重后记录）；
- 顶栏显示时 WebView 会留出 48dp，不会盖住页面内容；
- 每个页面都要自己引 `_bridge.js`，否则 `window.mini` 不存在；
- 全屏只隐藏宿主顶栏，不影响系统状态栏和手势。

## 4. 启动时序

| 进度 | 阶段 | 触发 |
| --- | --- | --- |
| 4% | 读取清单 | 原生读到 `mini.json` |
| 12% | 启动 JS 运行时 | `runtime.html` 开始加载 |
| 30% | 运行时就绪 | `onPageFinished` |
| 55% | 后端已启动 | `app.js` 执行完并调用 `booted()` |
| 62% | 加载界面 | `entry` 开始加载 |
| 88% | 界面已渲染 | 界面 `onPageFinished` |
| 100% | 就绪 | 界面调用 `mini.ready()`，或 700 ms 兜底 |

后端 9 秒内没 `booted()` 会走失败态（`type: "error"`），回到启动台。

## 5. HTTP API

基地址 `http://<phone-ip>:8790`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/` | 状态页 |
| GET | `/api/status` | `{ok,version,port,ip,ips,running,apps}` |
| GET | `/api/apps` | `{ok,apps:[{id,name,version,icon,description}]}` |
| POST | `/api/apps` | 安装，body 见下 |
| DELETE | `/api/apps/{id}` | 删除 |
| POST | `/api/apps/{id}/launch` | 启动 |
| GET | `/api/apps/{id}/export` | 导出 `.pmpkg`（zip 二进制） |
| POST | `/api/apps/import` | 导入 `.pmpkg`，body 直接是 zip 字节，`Content-Type: application/zip` |
| GET | `/api/apps/{id}/manifest` | 读清单 |
| GET | `/api/logs?limit=100` | 日志（最多 600 条环形缓冲） |
| GET | `/api/screenshot` | `{ok,png:"base64"}`，取当前可见 WebView |
| POST | `/api/echo` | 回显：`{ok,bytes,type,head}`，用于验证上传 |
| POST | `/api/mcp` 或 `/mcp` | MCP JSON-RPC |

安装 body：

```json
{
  "id": "hello",
  "manifest": { "name": "你好", "version": "1.0.0" },
  "files": { "index.html": "<!doctype html>...", "icon.svg": "<svg...>" },
  "encoding": "utf8"
}
```

`encoding` 为 `base64` 时 `files` 的值按 base64 解码（CLI 默认这么干，二进制安全）。
单包上限 48 MB，路径不能含 `..`、不能绝对路径。

## 5.5 小程序包（.pmpkg）与导入导出

`.pmpkg` 就是 zip，内容是小程序目录本身：

```
mini.json
index.html
app.js
icon.svg
...其它资源
```

- 导出时**不含** `data/`（键值存储）、`media/`（拍照/选的文件）、`.data/`、`_bridge.js`；
- 允许压缩包里再套一层目录（比如把 `myapp/` 整个压缩），导入时会自动识别唯一的顶层目录；
- 导入会覆盖同 `id` 的已有小程序，不做版本比较；
- 路径校验和单包上限（96MB 解压后）与安装接口一致。

界面上的入口：启动台右上角「导入」；长按任意小程序 → 详情面板里「导出 / 打开 / 删除」。
电脑上：

```bash
node tools/miniapp-cli.mjs export hello -o hello.pmpkg --host 192.168.1.5
node tools/miniapp-cli.mjs import hello.pmpkg --host 192.168.1.5
```

## 6. MCP

`POST /mcp`，JSON-RPC 2.0。支持 `initialize`、`notifications/initialized`、`ping`、`tools/list`、`tools/call`。

| 工具 | 参数 | 说明 |
| --- | --- | --- |
| `list_miniapps` | — | 列出小程序 |
| `install_miniapp` | `files`（必需）、`id`、`manifest`、`encoding` | 安装/更新 |
| `launch_miniapp` | `id` | 启动 |
| `remove_miniapp` | `id` | 删除 |
| `get_logs` | `limit`、`app` | 日志 |
| `screenshot` | — | 返回 `image/png` 内容块 |
| `host_status` | — | 宿主状态 |

返回标准 `content: [{type:"text"|"image"}]`，工具级错误置 `isError: true`。

## 6.5 权限

| 权限 | 用途 | 申请方式 |
| --- | --- | --- |
| `POST_NOTIFICATIONS` | 通知（Android 13+） | `mini.notify` 首次调用时弹窗 |
| `WRITE_EXTERNAL_STORAGE` / `READ_EXTERNAL_STORAGE`（≤32） | 共享存储（≤ Android 10） | `mini.storage.request()` |
| `MANAGE_EXTERNAL_STORAGE`（≥30） | 「所有文件访问」 | `mini.storage.request()` 打开系统设置页，用户手动打开后重新 `status()` |

相机用系统相机 Intent，**不申请 CAMERA 权限**；选文件 / 另存用 SAF，不需要存储权限。

## 7. 已知限制

- 数据库只支持小程序自己目录里的文件；想查系统里的库，先 `fs`/`storage` 把文件拷进来再 `mini.db.open`。

- 无鉴权、无 TLS、无会话管理（MCP 的 `Mcp-Session-Id` 未实现）。
- 并发安装同一 id 没有加锁，别同时推两次。
- 日志环 600 条，进程重启即清空。
- 小程序之间不共享存储；没有跨小程序跳转。
