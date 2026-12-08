package dev.pocketmini.host;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 宿主界面：小程序网格 + 启动进度 + 双 WebView 容器。
 *
 * 结构：
 *   shellWeb   —— 原生资产里的启动台（大图标网格）
 *   appWeb     —— 小程序自己的 index.html（界面层）
 *   rtWeb      —— 1x1 的隐藏 WebView，跑小程序的后端 app.js（JS 沙箱运行层）
 *
 * 两层之间只通过原生消息总线通信：mini.send -> runtime -> mini.onMessage。
 */
public class HostActivity extends Activity {
    public static final String VERSION = "0.3.0";

    private FrameLayout root;
    private WebView shellWeb;
    private WebView appWeb;
    private WebView rtWeb;
    private AppStore store;
    private SystemApi sysApi;
    private MiniDb miniDb;
    private Logs logs;
    private MiniHttp http;
    private int port = 0;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String current = null;
    private int launchToken = 0;
    private boolean booted = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new AppStore(this);
        logs = new Logs();
        sysApi = new SystemApi(this);
        miniDb = new MiniDb(store);
        store.seedBuiltins();

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#0B0F14"));

        shellWeb = newWebView("shell");
        shellWeb.addJavascriptInterface(new ShellBridge(), "MiniHost");
        root.addView(shellWeb, full());
        setContentView(root);
        shellWeb.loadUrl("file:///android_asset/shell/index.html");

        appWeb = newWebView("app");
        appWeb.setVisibility(View.INVISIBLE);
        appWeb.setAlpha(0f);
        appWeb.addJavascriptInterface(new AppBridge(), "MiniNative");
        root.addView(appWeb, full());

        rtWeb = newWebView("runtime");
        rtWeb.setVisibility(View.INVISIBLE);
        rtWeb.addJavascriptInterface(new RuntimeBridge(), "MiniRuntime");
        FrameLayout.LayoutParams tiny = new FrameLayout.LayoutParams(1, 1);
        root.addView(rtWeb, tiny);

        startServer();
    }

    private static FrameLayout.LayoutParams full() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    /** 已经在主线程就直接执行，避免排队后把新一次启动覆盖掉。 */
    public void runOnUi(Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else ui.post(r);
    }

    private WebView newWebView(final String tag) {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);
        w.setBackgroundColor(Color.parseColor("#0B0F14"));
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.setVerticalScrollBarEnabled(false);
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                onPageLoaded(tag, url);
            }

            @Override
            public void onReceivedError(WebView v, int errorCode, String description, String failingUrl) {
                if (failingUrl == null || !failingUrl.startsWith("file:")) return;
                if ("runtime".equals(tag)) {
                    runOnUi(() -> failLaunch("运行时加载失败：" + description));
                } else if ("app".equals(tag)) {
                    runOnUi(() -> failLaunch("界面加载失败：" + description));
                }
            }
        });
        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                String text = m.message() + " @" + m.sourceId() + ":" + m.lineNumber();
                logs.add(current, m.messageLevel().name(), text);
                return true;
            }
        });
        return w;
    }

    private void startServer() {
        new Thread(() -> {
            try {
                Api api = new Api(HostActivity.this, store, logs);
                http = new MiniHttp(api);
                int p = http.start(8790);
                port = p;
                JSONObject ev = new JSONObject();
                ev.put("type", "server");
                ev.put("port", p);
                ev.put("ip", Net.firstIp());
                emit(ev);
            } catch (Throwable e) {
                logs.add(null, "ERROR", "服务启动失败: " + e);
                JSONObject ev = new JSONObject();
                try {
                    ev.put("type", "serverError");
                    ev.put("message", String.valueOf(e.getMessage()));
                } catch (Exception ignored) {
                }
                emit(ev);
            }
        }, "mini-server").start();
    }

    // ---------------- 事件 / 进度 ----------------

    public void emit(final JSONObject ev) {
        final String json = ev.toString();
        ui.post(() -> {
            if (shellWeb != null) {
                shellWeb.evaluateJavascript("window.__hostEvent&&window.__hostEvent(" + JSONObject.quote(json) + ")", null);
            }
        });
    }

    private JSONObject simple(String type, String id) {
        JSONObject o = new JSONObject();
        try {
            o.put("type", type);
            o.put("id", id == null ? "" : id);
        } catch (Exception ignored) {
        }
        return o;
    }

    private void progress(int token, double value, String stage) {
        if (token != launchToken || current == null) return;
        try {
            JSONObject ev = new JSONObject();
            ev.put("type", "progress");
            ev.put("id", current);
            ev.put("value", Math.round(value * 100));
            ev.put("stage", stage);
            emit(ev);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 启动 / 关闭 ----------------

    public void launchApp(final String id) {
        ui.post(() -> {
            if (store.manifest(id) == null) {
                JSONObject ev = simple("error", id);
                try {
                    ev.put("message", "找不到小程序: " + id);
                } catch (Exception ignored) {
                }
                emit(ev);
                return;
            }
            if (current != null) closeApp(false);
            current = id;
            booted = false;
            final int token = ++launchToken;

            emit(simple("launch", id));
            progress(token, 0.04, "读取清单");
            appWeb.setVisibility(View.INVISIBLE);
            appWeb.setAlpha(0f);
            appWeb.loadUrl("about:blank");
            progress(token, 0.12, "启动 JS 运行时");
            rtWeb.loadUrl("file:///android_asset/runtime/runtime.html");

            ui.postDelayed(() -> {
                if (token == launchToken && current != null && !booted) {
                    failLaunch("后端启动超时：app.js 可能抛错，或没有加载");
                }
            }, 9000);
        });
    }

    private void loadAppPage(int token) {
        JSONObject m = store.manifest(current);
        if (m == null) {
            failLaunch("清单读取失败");
            return;
        }
        String entry = m.optString("entry", "index.html");
        File f = new File(store.dir(current), entry);
        if (!f.isFile()) {
            failLaunch("缺少界面文件: " + entry);
            return;
        }
        progress(token, 0.62, "加载界面");
        appWeb.loadUrl("file://" + f.getAbsolutePath());
    }

    private void finishLaunch(int token) {
        if (token != launchToken || current == null) return;
        if (appWeb.getVisibility() == View.VISIBLE && appWeb.getAlpha() > 0.5f) return;
        progress(token, 1.0, "就绪");
        emit(simple("opened", current));
        appWeb.setVisibility(View.VISIBLE);
        appWeb.setAlpha(0f);
        appWeb.animate().alpha(1f).setDuration(220).start();
    }

    private void failLaunch(String msg) {
        if (current == null) return;
        String appId = current;
        logs.add(appId, "ERROR", msg);
        launchToken++;
        current = null;
        booted = false;
        appWeb.setVisibility(View.INVISIBLE);
        appWeb.setAlpha(0f);
        appWeb.loadUrl("about:blank");
        rtWeb.loadUrl("about:blank");
        JSONObject ev = simple("error", appId);
        try {
            ev.put("message", msg);
        } catch (Exception ignored) {
        }
        emit(ev);
    }

    public void closeApp(final boolean notify) {
        runOnUi(() -> {
            launchToken++;
            current = null;
            booted = false;
            if (sysApi != null) sysApi.stopAll();
            if (miniDb != null) miniDb.closeAll();
            appWeb.animate().cancel();
            appWeb.setVisibility(View.INVISIBLE);
            appWeb.setAlpha(0f);
            appWeb.loadUrl("about:blank");
            rtWeb.loadUrl("about:blank");
            if (notify) emit(simple("closed", ""));
        });
    }

    private void onPageLoaded(String tag, String url) {
        if (url == null || !url.startsWith("file:")) return;
        if ("runtime".equals(tag)) {
            if (current == null) return;
            final int token = launchToken;
            progress(token, 0.30, "运行时就绪");
            rtWeb.evaluateJavascript("window.__rtBoot&&__rtBoot()", null);
        } else if ("app".equals(tag)) {
            if (current == null) return;
            final int token = launchToken;
            progress(token, 0.88, "界面已渲染");
            ui.postDelayed(() -> {
                if (token == launchToken && current != null) finishLaunch(token);
            }, 700);
        }
    }

    public java.io.File appDir() {
        return current == null ? null : store.dir(current);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        if (sysApi != null) sysApi.onResult(requestCode, resultCode, data);
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (sysApi != null) sysApi.onPermissionResult(requestCode, permissions, grantResults);
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    public void onAppsChanged() {
        emit(simple("apps", ""));
    }

    @Override
    public void onBackPressed() {
        if (current != null) {
            closeApp(true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (http != null) http.stop();
        for (WebView w : new WebView[]{shellWeb, appWeb, rtWeb}) {
            if (w == null) continue;
            try {
                w.loadUrl("about:blank");
                w.destroy();
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    private static String dbErr(Throwable e) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", false);
            o.put("error", String.valueOf(e.getMessage()));
            return o.toString();
        } catch (Exception ignored) {
            return "{\"ok\":false,\"error\":\"db error\"}";
        }
    }

    // ---------------- 状态 / 截图 ----------------

    public String statusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("app", "pocketmini");
            o.put("version", VERSION);
            o.put("port", port);
            o.put("ip", Net.firstIp());
            JSONArray ips = new JSONArray();
            for (String ip : Net.ips()) ips.put(ip);
            o.put("ips", ips);
            o.put("running", current == null ? JSONObject.NULL : current);
            o.put("apps", store.list().length());
            o.put("sdk", android.os.Build.VERSION.SDK_INT);
            o.put("device", android.os.Build.MODEL);
            return o.toString();
        } catch (Exception e) {
            return "{\"ok\":false}";
        }
    }

    public String screenshotBase64() {
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] out = new String[1];
        ui.post(() -> {
            try {
                WebView w = appWeb.getVisibility() == View.VISIBLE ? appWeb : shellWeb;
                int wd = Math.max(1, w.getWidth());
                int ht = Math.max(1, w.getHeight());
                Bitmap bmp = Bitmap.createBitmap(wd, ht, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                w.draw(c);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
                out[0] = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
                bmp.recycle();
            } catch (Throwable t) {
                out[0] = null;
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return out[0];
    }

    // ---------------- JS 桥 ----------------

    private class ShellBridge {
        @JavascriptInterface
        public String apps() {
            return store.list().toString();
        }

        @JavascriptInterface
        public String status() {
            return statusJson();
        }

        @JavascriptInterface
        public void launch(String id) {
            launchApp(id);
        }

        @JavascriptInterface
        public void close() {
            closeApp(true);
        }

        @JavascriptInterface
        public void remove(final String id) {
            ui.post(() -> {
                if (id != null && id.equals(current)) closeApp(false);
                store.delete(id);
                emit(simple("apps", ""));
            });
        }

        @JavascriptInterface
        public void log(String msg) {
            logs.add("shell", "INFO", msg);
        }

        @JavascriptInterface
        public void copy(final String text) {
            ui.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("pocketmini", text));
                    Toast.makeText(HostActivity.this, "已复制", Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            });
        }

        @JavascriptInterface
        public void toast(String msg) {
            ui.post(() -> Toast.makeText(HostActivity.this, msg == null ? "" : msg, Toast.LENGTH_SHORT).show());
        }
    }

    private class AppBridge {
        @JavascriptInterface
        public String id() {
            return current == null ? "" : current;
        }

        @JavascriptInterface
        public String manifest() {
            JSONObject m = store.manifest(current);
            return m == null ? "{}" : m.toString();
        }

        @JavascriptInterface
        public void send(String json) {
            if (json == null || current == null) return;
            rtWeb.post(() -> rtWeb.evaluateJavascript(
                    "window.__miniMsg&&window.__miniMsg(" + JSONObject.quote(json) + ")", null));
        }

        @JavascriptInterface
        public void ready() {
            ui.post(() -> finishLaunch(launchToken));
        }

        @JavascriptInterface
        public void close() {
            closeApp(true);
        }

        @JavascriptInterface
        public void log(String level, String msg) {
            logs.add(current, level == null ? "INFO" : level, msg);
        }

        @JavascriptInterface
        public void sys(String reqId, String kind, String args) {
            JSONObject a;
            try {
                a = new JSONObject(args == null ? "{}" : args);
            } catch (Exception e) {
                a = new JSONObject();
            }
            sysApi.handle(appWeb, reqId, kind, a);
        }

        @JavascriptInterface
        public String contentUri(String path) {
            return sysApi.contentUriFor(path);
        }

        @JavascriptInterface
        public String host() {
            return "http://127.0.0.1:" + port;
        }

        @JavascriptInterface
        public String dbOpen(String path, boolean readOnly) {
            try {
                return miniDb.open(current, path, readOnly).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbQuery(int id, String sql, String params) {
            try {
                return miniDb.query(current, id, sql, new JSONArray(params == null ? "[]" : params)).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbExec(int id, String sql, String params) {
            try {
                return miniDb.exec(current, id, sql, new JSONArray(params == null ? "[]" : params)).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbTables(int id) {
            try {
                return miniDb.tables(current, id).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public void dbClose(int id) {
            miniDb.close(current, id);
        }

        @JavascriptInterface
        public String kvGet(String k) {
            return store.kvGet(current, k);
        }

        @JavascriptInterface
        public void kvSet(String k, String v) {
            store.kvSet(current, k, v);
        }

        @JavascriptInterface
        public void toast(String msg) {
            ui.post(() -> Toast.makeText(HostActivity.this, msg == null ? "" : msg, Toast.LENGTH_SHORT).show());
        }
    }

    private class RuntimeBridge {
        @JavascriptInterface
        public String appId() {
            return current == null ? "" : current;
        }

        @JavascriptInterface
        public String read(String path) {
            return store.read(current, path);
        }

        @JavascriptInterface
        public boolean write(String path, String data) {
            return store.write(current, path, data);
        }

        @JavascriptInterface
        public String list(String path) {
            return store.listDir(current, path);
        }

        @JavascriptInterface
        public boolean remove(String path) {
            return store.remove(current, path);
        }

        @JavascriptInterface
        public boolean exists(String path) {
            return store.exists(current, path);
        }

        @JavascriptInterface
        public void sys(String reqId, String kind, String args) {
            JSONObject a;
            try {
                a = new JSONObject(args == null ? "{}" : args);
            } catch (Exception e) {
                a = new JSONObject();
            }
            sysApi.handle(rtWeb, reqId, kind, a);
        }

        @JavascriptInterface
        public String contentUri(String path) {
            return sysApi.contentUriFor(path);
        }

        @JavascriptInterface
        public String host() {
            return "http://127.0.0.1:" + port;
        }

        @JavascriptInterface
        public String readBase64(String path) {
            return store.readBase64(current, path);
        }

        @JavascriptInterface
        public boolean writeBase64(String path, String data) {
            return store.writeBase64(current, path, data);
        }

        @JavascriptInterface
        public String dbOpen(String path, boolean readOnly) {
            try {
                return miniDb.open(current, path, readOnly).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbQuery(int id, String sql, String params) {
            try {
                return miniDb.query(current, id, sql, new JSONArray(params == null ? "[]" : params)).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbExec(int id, String sql, String params) {
            try {
                return miniDb.exec(current, id, sql, new JSONArray(params == null ? "[]" : params)).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public String dbTables(int id) {
            try {
                return miniDb.tables(current, id).toString();
            } catch (Throwable e) {
                return dbErr(e);
            }
        }

        @JavascriptInterface
        public void dbClose(int id) {
            miniDb.close(current, id);
        }

        @JavascriptInterface
        public String stat(String path) {
            return store.stat(current, path);
        }

        @JavascriptInterface
        public boolean mkdir(String path) {
            return store.mkdir(current, path);
        }

        @JavascriptInterface
        public boolean rename(String from, String to) {
            return store.rename(current, from, to);
        }

        @JavascriptInterface
        public boolean copy(String from, String to) {
            return store.copy(current, from, to);
        }

        @JavascriptInterface
        public boolean append(String path, String text) {
            return store.append(current, path, text);
        }

        @JavascriptInterface
        public String env() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", current == null ? "" : current);
                o.put("hostVersion", VERSION);
                o.put("sdk", 1);
            } catch (Exception ignored) {
            }
            return o.toString();
        }

        @JavascriptInterface
        public void log(String level, String msg) {
            logs.add(current, level == null ? "INFO" : level, msg);
        }

        @JavascriptInterface
        public void booted() {
            ui.post(() -> {
                if (current == null || booted) return;
                booted = true;
                int token = launchToken;
                progress(token, 0.55, "后端已启动");
                loadAppPage(token);
            });
        }

        @JavascriptInterface
        public void fail(String msg) {
            final String m = msg == null ? "未知错误" : msg;
            ui.post(() -> failLaunch(m));
        }

        @JavascriptInterface
        public void send(String json) {
            if (json == null || current == null) return;
            appWeb.post(() -> appWeb.evaluateJavascript(
                    "window.__miniMsg&&window.__miniMsg(" + JSONObject.quote(json) + ")", null));
        }

        @JavascriptInterface
        public void http(final String reqId, final String url, final String method,
                         final String headersJson, final String body) {
            new Thread(() -> {
                int status = 0;
                String resp = "";
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setRequestMethod(method == null || method.isEmpty() ? "GET" : method.toUpperCase());
                    c.setConnectTimeout(12000);
                    c.setReadTimeout(15000);
                    c.setInstanceFollowRedirects(true);
                    try {
                        JSONObject h = new JSONObject(headersJson == null ? "{}" : headersJson);
                        Iterator<String> it = h.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            c.setRequestProperty(k, h.optString(k));
                        }
                    } catch (Exception ignored) {
                    }
                    if (body != null && !body.isEmpty()) {
                        c.setDoOutput(true);
                        OutputStream os = c.getOutputStream();
                        os.write(body.getBytes("UTF-8"));
                        os.close();
                    }
                    status = c.getResponseCode();
                    InputStream is = status >= 400 ? c.getErrorStream() : c.getInputStream();
                    if (is != null) {
                        byte[] b = AppStore.readAll(is);
                        is.close();
                        resp = new String(b, "UTF-8");
                        if (resp.length() > 2 * 1024 * 1024) resp = resp.substring(0, 2 * 1024 * 1024);
                    }
                } catch (Throwable e) {
                    status = 0;
                    resp = String.valueOf(e.getMessage());
                }
                final int st = status;
                final String rb = resp;
                rtWeb.post(() -> rtWeb.evaluateJavascript(
                        "window.__httpCb&&window.__httpCb(" + JSONObject.quote(reqId) + "," + st + ","
                                + JSONObject.quote("{}") + "," + JSONObject.quote(rb) + ")", null));
            }, "mini-fetch").start();
        }
    }
}
