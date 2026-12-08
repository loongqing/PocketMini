package dev.pocketmini.host;

import org.json.JSONArray;
import org.json.JSONObject;

/** MCP (Model Context Protocol) JSON-RPC over HTTP 实现。 */
public final class Mcp {
    private final HostActivity host;
    private final AppStore store;
    private final Logs logs;

    public Mcp(HostActivity host, AppStore store, Logs logs) {
        this.host = host;
        this.store = store;
        this.logs = logs;
    }

    public MiniHttp.Resp handle(MiniHttp.Req r) {
        if (!"POST".equals(r.method)) {
            return MiniHttp.Resp.error(405, "MCP 只接受 POST (JSON-RPC)");
        }
        Object id = null;
        try {
            JSONObject req = new JSONObject(r.text());
            if (req.has("id")) id = req.opt("id");
            String method = req.optString("method", "");
            JSONObject params = req.optJSONObject("params");
            if (params == null) params = new JSONObject();

            if (method.isEmpty()) return error(id, -32600, "invalid request");
            if (method.startsWith("notifications/")) return MiniHttp.Resp.of(202, "", "text/plain");
            if ("initialize".equals(method)) return result(id, initialize(params));
            if ("ping".equals(method)) return result(id, new JSONObject());
            if ("tools/list".equals(method)) {
                JSONObject res = new JSONObject();
                res.put("tools", tools());
                return result(id, res);
            }
            if ("tools/call".equals(method)) return result(id, call(params));
            return error(id, -32601, "method not found: " + method);
        } catch (Exception e) {
            return error(id, -32700, String.valueOf(e.getMessage()));
        }
    }

    private JSONObject initialize(JSONObject params) throws Exception {
        JSONObject res = new JSONObject();
        res.put("protocolVersion", params.optString("protocolVersion", "2025-06-18"));
        JSONObject tools = new JSONObject();
        tools.put("listChanged", false);
        JSONObject caps = new JSONObject();
        caps.put("tools", tools);
        res.put("capabilities", caps);
        JSONObject info = new JSONObject();
        info.put("name", "pocketmini");
        info.put("title", "口袋小程序");
        info.put("version", HostActivity.VERSION);
        res.put("serverInfo", info);
        res.put("instructions",
                "运行在 Android 手机上的小程序宿主。用 install_miniapp 推送 HTML/JS 小程序，用 launch_miniapp 启动，"
                        + "list_miniapps / get_logs / screenshot 用来观察结果。");
        return res;
    }

    private JSONArray tools() throws Exception {
        JSONArray a = new JSONArray();
        a.put(tool("list_miniapps", "列出手机上已安装的小程序（id、名称、版本、图标）", emptySchema()));
        a.put(tool("install_miniapp", "安装或覆盖更新一个小程序。files 是「相对路径 -> 文件内容」，默认 UTF-8 文本；"
                + "encoding=base64 时按 base64 解码。manifest 可写 name/version/icon/entry/backend/description，"
                + "也可以直接在 files 里放 mini.json。", installSchema()));
        a.put(tool("launch_miniapp", "在手机屏幕上打开一个小程序，宿主会显示启动进度。",
                schemaOf(new String[][]{{"id", "string", "小程序 id"}}, new String[]{"id"})));
        a.put(tool("remove_miniapp", "从手机删除一个小程序。",
                schemaOf(new String[][]{{"id", "string", "小程序 id"}}, new String[]{"id"})));
        a.put(tool("get_logs", "读取手机端日志（宿主 + 小程序 console）。",
                schemaOf(new String[][]{
                        {"limit", "integer", "最多返回多少条，默认 50"},
                        {"app", "string", "只看某个小程序的日志，可省略"}}, null)));
        a.put(tool("screenshot", "截取手机当前画面（PNG base64），用来确认小程序是否真的渲染出来了。", emptySchema()));
        a.put(tool("host_status", "查看宿主版本、局域网 IP 和端口、当前运行的小程序。", emptySchema()));
        return a;
    }

    private static JSONObject emptySchema() throws Exception {
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", new JSONObject());
        return s;
    }

    private static JSONObject schemaOf(String[][] props, String[] required) throws Exception {
        JSONObject p = new JSONObject();
        for (String[] row : props) {
            JSONObject d = new JSONObject();
            d.put("type", row[1]);
            d.put("description", row[2]);
            p.put(row[0], d);
        }
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", p);
        if (required != null) {
            JSONArray r = new JSONArray();
            for (String k : required) r.put(k);
            s.put("required", r);
        }
        return s;
    }

    private static JSONObject installSchema() throws Exception {
        JSONObject files = new JSONObject();
        files.put("type", "object");
        files.put("description", "相对路径 -> 文件内容");
        files.put("additionalProperties", new JSONObject().put("type", "string"));

        JSONObject manifest = new JSONObject();
        manifest.put("type", "object");
        manifest.put("description", "name/version/icon/entry/backend/description");

        JSONObject props = new JSONObject();
        props.put("id", new JSONObject().put("type", "string").put("description", "小程序 id（小写字母数字）"));
        props.put("manifest", manifest);
        props.put("files", files);
        JSONArray enc = new JSONArray();
        enc.put("utf8");
        enc.put("base64");
        props.put("encoding", new JSONObject().put("type", "string").put("enum", enc));

        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", props);
        s.put("required", new JSONArray().put("files"));
        return s;
    }

    private static JSONObject tool(String name, String desc, JSONObject schema) throws Exception {
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        t.put("inputSchema", schema);
        return t;
    }

    private JSONObject call(JSONObject params) throws Exception {
        String name = params.optString("name", "");
        JSONObject args = params.optJSONObject("arguments");
        if (args == null) args = new JSONObject();

        if ("list_miniapps".equals(name)) {
            return text(store.list().toString(2));
        }
        if ("install_miniapp".equals(name)) {
            JSONObject res = store.install(args);
            host.onAppsChanged();
            logs.add(null, "INFO", "MCP 安装 " + res.optString("id"));
            return text("已安装：" + res.optString("name") + " (" + res.optString("id")
                    + " v" + res.optString("version") + ")");
        }
        if ("launch_miniapp".equals(name)) {
            String id = args.optString("id", "");
            if (store.manifest(id) == null) return err("找不到小程序: " + id);
            host.launchApp(id);
            return text("已通知手机启动 " + id + "，宿主会显示启动进度。");
        }
        if ("remove_miniapp".equals(name)) {
            String id = args.optString("id", "");
            if (store.manifest(id) == null) return err("找不到小程序: " + id);
            store.delete(id);
            host.onAppsChanged();
            return text("已删除 " + id);
        }
        if ("get_logs".equals(name)) {
            int limit = args.optInt("limit", 50);
            String only = args.optString("app", "");
            JSONArray arr = logs.list(Math.max(1, Math.min(500, limit * 4)));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject l = arr.optJSONObject(i);
                if (l == null) continue;
                if (!only.isEmpty() && !only.equals(l.optString("app"))) continue;
                sb.append(l.optString("time")).append(" [").append(l.optString("app")).append("] ")
                        .append(l.optString("level")).append(' ').append(l.optString("msg")).append('\n');
            }
            return text(sb.length() == 0 ? "（暂无日志）" : sb.toString());
        }
        if ("screenshot".equals(name)) {
            String b64 = host.screenshotBase64();
            if (b64 == null) return err("截图失败：界面还没准备好");
            JSONArray content = new JSONArray();
            JSONObject t = new JSONObject();
            t.put("type", "text");
            t.put("text", "当前手机画面");
            content.put(t);
            JSONObject img = new JSONObject();
            img.put("type", "image");
            img.put("data", b64);
            img.put("mimeType", "image/png");
            content.put(img);
            JSONObject o = new JSONObject();
            o.put("content", content);
            o.put("isError", false);
            return o;
        }
        if ("host_status".equals(name)) return text(host.statusJson());
        return err("未知工具: " + name);
    }

    private JSONObject text(String s) throws Exception {
        JSONArray a = new JSONArray();
        JSONObject c = new JSONObject();
        c.put("type", "text");
        c.put("text", s);
        a.put(c);
        JSONObject o = new JSONObject();
        o.put("content", a);
        o.put("isError", false);
        return o;
    }

    private JSONObject err(String s) throws Exception {
        JSONObject o = text(s);
        o.put("isError", true);
        return o;
    }

    private MiniHttp.Resp result(Object id, JSONObject res) {
        try {
            JSONObject o = new JSONObject();
            o.put("jsonrpc", "2.0");
            o.put("id", id == null ? JSONObject.NULL : id);
            o.put("result", res);
            return MiniHttp.Resp.json(o.toString());
        } catch (Exception e) {
            return MiniHttp.Resp.error(500, "encode error");
        }
    }

    private MiniHttp.Resp error(Object id, int code, String msg) {
        try {
            JSONObject e = new JSONObject();
            e.put("code", code);
            e.put("message", msg == null ? "error" : msg);
            JSONObject o = new JSONObject();
            o.put("jsonrpc", "2.0");
            o.put("id", id == null ? JSONObject.NULL : id);
            o.put("error", e);
            return MiniHttp.Resp.json(o.toString());
        } catch (Exception ex) {
            return MiniHttp.Resp.error(500, "error");
        }
    }
}
