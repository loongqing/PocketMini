package dev.pocketmini.host;

import org.json.JSONObject;

import java.net.URLDecoder;

/** REST + MCP 路由。 */
public final class Api implements MiniHttp.Handler {
    private final HostActivity host;
    private final AppStore store;
    private final Logs logs;
    private final Mcp mcp;

    public Api(HostActivity host, AppStore store, Logs logs) {
        this.host = host;
        this.store = store;
        this.logs = logs;
        this.mcp = new Mcp(host, store, logs);
    }

    @Override
    public MiniHttp.Resp handle(MiniHttp.Req r) {
        try {
            if ("OPTIONS".equals(r.method)) return MiniHttp.Resp.of(204, "", "text/plain");
            String p = r.path == null ? "/" : r.path;

            if (p.equals("/") || p.equals("/index.html")) {
                return MiniHttp.Resp.of(200, infoPage(), "text/html; charset=utf-8");
            }
            if (p.equals("/api/status")) return MiniHttp.Resp.json(host.statusJson());

            if (p.equals("/api/apps") || p.equals("/api/miniapps")) {
                if ("GET".equals(r.method)) {
                    JSONObject o = new JSONObject();
                    o.put("ok", true);
                    o.put("apps", store.list());
                    return MiniHttp.Resp.json(o.toString());
                }
                if ("POST".equals(r.method)) {
                    JSONObject res = store.install(new JSONObject(r.text()));
                    host.onAppsChanged();
                    logs.add(null, "INFO", "已安装小程序 " + res.optString("id") + " (" + res.optInt("bytes") + "B)");
                    return MiniHttp.Resp.json(res.toString());
                }
                return MiniHttp.Resp.error(405, "只支持 GET / POST");
            }

            if (p.equals("/api/apps/import") && "POST".equals(r.method)) {
                JSONObject res = store.importPackage(new java.io.ByteArrayInputStream(r.body));
                host.onAppsChanged();
                logs.add(null, "INFO", "导入小程序 " + res.optString("id"));
                return MiniHttp.Resp.json(res.toString());
            }

            String base = p.startsWith("/api/apps/") ? "/api/apps/"
                    : p.startsWith("/api/miniapps/") ? "/api/miniapps/" : null;
            if (base != null) {
                String tail = p.substring(base.length());
                String id = tail;
                String action = "";
                int i = tail.indexOf('/');
                if (i >= 0) {
                    id = tail.substring(0, i);
                    action = tail.substring(i + 1);
                }
                id = URLDecoder.decode(id, "UTF-8");

                if (action.isEmpty() && "DELETE".equals(r.method)) {
                    store.delete(id);
                    host.onAppsChanged();
                    return MiniHttp.Resp.json("{\"ok\":true,\"id\":\"" + id + "\"}");
                }
                if (action.equals("export") && "GET".equals(r.method)) {
                    java.io.File f = store.exportPackage(id);
                    MiniHttp.Resp resp = new MiniHttp.Resp();
                    resp.type = "application/zip";
                    resp.body = AppStore.readBytes(f);
                    return resp;
                }
                if (action.equals("launch") && "POST".equals(r.method)) {
                    if (store.manifest(id) == null) return MiniHttp.Resp.error(404, "找不到小程序: " + id);
                    host.launchApp(id);
                    return MiniHttp.Resp.json("{\"ok\":true,\"id\":\"" + id + "\",\"msg\":\"已发送启动指令\"}");
                }
                if (action.equals("manifest") && "GET".equals(r.method)) {
                    JSONObject m = store.manifest(id);
                    if (m == null) return MiniHttp.Resp.error(404, "找不到小程序: " + id);
                    return MiniHttp.Resp.json(m.toString());
                }
                return MiniHttp.Resp.error(404, "未知操作: " + action);
            }

            if (p.equals("/api/logs")) {
                int limit = 100;
                try {
                    limit = Integer.parseInt(param(r.query, "limit", "100"));
                } catch (Exception ignored) {
                }
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("logs", logs.list(Math.max(1, Math.min(500, limit))));
                return MiniHttp.Resp.json(o.toString());
            }

            if (p.equals("/api/screenshot")) {
                String b64 = host.screenshotBase64();
                if (b64 == null) return MiniHttp.Resp.error(500, "截图失败");
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("png", b64);
                return MiniHttp.Resp.json(o.toString());
            }

            if (p.equals("/api/echo") && "POST".equals(r.method)) {
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("bytes", r.body.length);
                o.put("type", r.header("content-type"));
                String t = r.text();
                o.put("head", t.length() > 300 ? t.substring(0, 300) : t);
                return MiniHttp.Resp.json(o.toString());
            }

            if (p.equals("/api/mcp") || p.equals("/mcp")) return mcp.handle(r);

            return MiniHttp.Resp.error(404, "未知路径: " + p);
        } catch (Exception e) {
            return MiniHttp.Resp.error(500, String.valueOf(e.getMessage()));
        }
    }

    private static String param(String query, String key, String def) {
        if (query == null) return def;
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0 && kv.substring(0, i).equals(key)) {
                try {
                    return URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                } catch (Exception e) {
                    return def;
                }
            }
        }
        return def;
    }

    private String infoPage() {
        String ip = Net.firstIp();
        int p = portOf();
        String url = "http://" + ip + ":" + p;
        return "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>口袋小程序</title>"
                + "<body style='font:15px/1.6 system-ui;background:#0B0F14;color:#E6EDF3;padding:28px'>"
                + "<h1 style='font-size:22px'>口袋小程序 PocketMini</h1>"
                + "<p style='color:#8B98A5'>宿主正在运行，MCP 端点：<code style='color:#2DD4BF'>" + url + "/mcp</code></p>"
                + "<pre style='background:#151B23;padding:14px;border-radius:12px;color:#9FB0C0'>"
                + "GET  /api/status       宿主状态\n"
                + "GET  /api/apps         列出小程序\n"
                + "POST /api/apps         安装小程序 (JSON)\n"
                + "POST /api/apps/{id}/launch  启动\n"
                + "DEL  /api/apps/{id}    卸载\n"
                + "GET  /api/logs         日志\n"
                + "GET  /api/screenshot   截图\n"
                + "POST /mcp              MCP JSON-RPC</pre>"
                + "<p style='color:#5F6B76'>电脑端：node tools/miniapp-cli.mjs deploy ./examples/hello --host " + ip + "</p>"
                + "</body>";
    }

    private int portOf() {
        try {
            return new JSONObject(host.statusJson()).optInt("port", 0);
        } catch (Exception e) {
            return 0;
        }
    }
}
