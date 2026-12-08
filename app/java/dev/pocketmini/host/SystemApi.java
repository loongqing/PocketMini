package dev.pocketmini.host;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.database.Cursor;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 小程序与系统交互：传感器、拍照、选文件、另存为、分享、multipart 上传。
 *
 * 全部走异步回调：JS 侧 mini.sensors / mini.camera / mini.file / mini.upload，
 * 原生侧把结果通过 __sysCb(reqId, ok, payloadJson) 回给发起的那一层 WebView。
 * 涉及界面的操作（相机、文件选择器）会弹系统界面，用户取消 → ok=false("用户取消")。
 */
public final class SystemApi {
    public static final String AUTHORITY = "dev.pocketmini.host.files";
    private static final int MAX_PICK = 64 * 1024 * 1024;
    private static final int MAX_SAVE = 32 * 1024 * 1024;

    private final HostActivity host;
    private final Context ctx;
    private final SensorManager sm;
    private final Map<Integer, Pending> pending = new HashMap<>();
    private final Map<String, Watch> watches = new HashMap<>();
    private final Map<Integer, PermWaiter> permWaiters = new HashMap<>();
    private int seq = 3000;
    private int permSeq = 5000;

    public SystemApi(HostActivity host) {
        this.host = host;
        this.ctx = host.getApplicationContext();
        this.sm = (SensorManager) ctx.getSystemService(Context.SENSOR_SERVICE);
    }

    private static final class Pending {
        WebView web;
        String reqId;
        String kind;
        File file;
        byte[] bytes;
        String name;
    }

    private static final class Watch {
        final SensorEventListener listener;
        final Sensor sensor;

        Watch(SensorEventListener l, Sensor s) {
            listener = l;
            sensor = s;
        }
    }

    // ---------------- 入口 ----------------

    public void handle(WebView web, String reqId, String kind, JSONObject a) {
        try {
            switch (kind) {
                case "sensors.list":
                    reply(web, reqId, true, sensorsList());
                    break;
                case "sensors.watch":
                    host.runOnUi(() -> startWatch(web, reqId, a.optString("type", "")));
                    break;
                case "sensors.stop":
                    host.runOnUi(() -> stopWatch(reqId));
                    break;
                case "camera.take":
                    host.runOnUi(() -> takePhoto(web, reqId));
                    break;
                case "file.pick":
                    host.runOnUi(() -> pickFile(web, reqId, a));
                    break;
                case "file.save":
                    saveFile(web, reqId, a);
                    break;
                case "file.share":
                    host.runOnUi(() -> shareFile(web, reqId, a));
                    break;
                case "file.url": {
                    JSONObject o = new JSONObject();
                    o.put("url", contentUri(appFile(a.optString("path"))).toString());
                    reply(web, reqId, true, o);
                    break;
                }
                case "net.upload":
                    upload(web, reqId, a);
                    break;
                case "notify":
                    notify(web, reqId, a);
                    break;
                case "storage.status":
                    reply(web, reqId, true, storageStatus());
                    break;
                case "storage.request":
                    host.runOnUi(() -> requestStorage(web, reqId));
                    break;
                case "storage.list":
                    reply(web, reqId, true, storageList(a.optString("path", "")));
                    break;
                case "storage.read":
                    reply(web, reqId, true, storageRead(a.optString("path", "")));
                    break;
                case "storage.write":
                    reply(web, reqId, true, storageWrite(a));
                    break;
                case "storage.delete":
                    reply(web, reqId, true, storageDelete(a.optString("path", "")));
                    break;
                case "storage.mkdir":
                    reply(web, reqId, true, storageMkdir(a.optString("path", "")));
                    break;
                default:
                    reply(web, reqId, false, err("未知 system 能力: " + kind));
            }
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    public void onResult(int requestCode, int resultCode, Intent data) {
        Pending p = pending.remove(requestCode);
        if (p == null) return;
        if (resultCode != Activity.RESULT_OK) {
            reply(p.web, p.reqId, false, err("用户取消"));
            return;
        }
        try {
            switch (p.kind) {
                case "camera": {
                    if (p.file == null || !p.file.isFile() || p.file.length() == 0) {
                        reply(p.web, p.reqId, false, err("拍照失败：没有拿到照片"));
                        return;
                    }
                    JSONObject o = new JSONObject();
                    o.put("path", rel(p.file));
                    o.put("bytes", p.file.length());
                    o.put("url", contentUri(p.file).toString());
                    o.put("mime", "image/jpeg");
                    reply(p.web, p.reqId, true, o);
                    break;
                }
                case "pick": {
                    Uri uri = data == null ? null : data.getData();
                    if (uri == null) {
                        reply(p.web, p.reqId, false, err("没有选择文件"));
                        return;
                    }
                    String name = displayName(uri);
                    File dir = new File(host.appDir(), "media");
                    if (!dir.exists()) dir.mkdirs();
                    File out = new File(dir, "pick-" + System.currentTimeMillis() + "-" + sanitize(name));
                    InputStream in = ctx.getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("读不到文件");
                    long total;
                    try {
                        total = copyLimited(in, new FileOutputStream(out), MAX_PICK);
                    } finally {
                        try { in.close(); } catch (Exception ignored) {}
                    }
                    JSONObject o = new JSONObject();
                    o.put("path", rel(out));
                    o.put("name", name);
                    o.put("bytes", total);
                    o.put("url", contentUri(out).toString());
                    o.put("mime", mimeOf(name));
                    reply(p.web, p.reqId, true, o);
                    break;
                }
                case "save": {
                    Uri uri = data == null ? null : data.getData();
                    if (uri == null) {
                        reply(p.web, p.reqId, false, err("没有选择保存位置"));
                        return;
                    }
                    OutputStream os = ctx.getContentResolver().openOutputStream(uri);
                    if (os == null) throw new Exception("无法写入");
                    try {
                        os.write(p.bytes);
                        os.flush();
                    } finally {
                        try { os.close(); } catch (Exception ignored) {}
                    }
                    JSONObject o = new JSONObject();
                    o.put("uri", uri.toString());
                    o.put("name", p.name);
                    o.put("bytes", p.bytes.length);
                    reply(p.web, p.reqId, true, o);
                    break;
                }
                default:
                    reply(p.web, p.reqId, false, err("未知操作"));
            }
        } catch (Throwable e) {
            reply(p.web, p.reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    public void stopAll() {
        for (String id : new ArrayList<>(watches.keySet())) stopWatch(id);
        pending.clear();
    }

    // ---------------- 传感器 ----------------

    private JSONObject sensorsList() throws Exception {
        JSONArray arr = new JSONArray();
        if (sm != null) {
            List<Sensor> all = sm.getSensorList(Sensor.TYPE_ALL);
            for (Sensor s : all) {
                String n = sensorName(s.getType());
                if (n == null) continue;
                JSONObject o = new JSONObject();
                o.put("type", n);
                o.put("name", s.getName());
                o.put("vendor", s.getVendor());
                arr.put(o);
            }
        }
        JSONObject res = new JSONObject();
        res.put("sensors", arr);
        return res;
    }

    private static String sensorName(int type) {
        switch (type) {
            case Sensor.TYPE_ACCELEROMETER: return "accelerometer";
            case Sensor.TYPE_GYROSCOPE: return "gyroscope";
            case Sensor.TYPE_MAGNETIC_FIELD: return "magnetometer";
            case Sensor.TYPE_LIGHT: return "light";
            case Sensor.TYPE_PROXIMITY: return "proximity";
            case Sensor.TYPE_PRESSURE: return "pressure";
            case Sensor.TYPE_GRAVITY: return "gravity";
            case Sensor.TYPE_LINEAR_ACCELERATION: return "linear";
            case Sensor.TYPE_ROTATION_VECTOR: return "rotation";
            case Sensor.TYPE_RELATIVE_HUMIDITY: return "humidity";
            case Sensor.TYPE_AMBIENT_TEMPERATURE: return "temperature";
            case Sensor.TYPE_STEP_COUNTER: return "steps";
            default: return null;
        }
    }

    private static int sensorType(String name) {
        switch (name) {
            case "accelerometer": return Sensor.TYPE_ACCELEROMETER;
            case "gyroscope": return Sensor.TYPE_GYROSCOPE;
            case "magnetometer": return Sensor.TYPE_MAGNETIC_FIELD;
            case "light": return Sensor.TYPE_LIGHT;
            case "proximity": return Sensor.TYPE_PROXIMITY;
            case "pressure": return Sensor.TYPE_PRESSURE;
            case "gravity": return Sensor.TYPE_GRAVITY;
            case "linear": return Sensor.TYPE_LINEAR_ACCELERATION;
            case "rotation": return Sensor.TYPE_ROTATION_VECTOR;
            case "humidity": return Sensor.TYPE_RELATIVE_HUMIDITY;
            case "temperature": return Sensor.TYPE_AMBIENT_TEMPERATURE;
            case "steps": return Sensor.TYPE_STEP_COUNTER;
            default: return -1;
        }
    }

    private void startWatch(WebView web, String reqId, String type) {
        try {
            if (sm == null) {
                reply(web, reqId, false, err("设备没有传感器服务"));
                return;
            }
            Sensor s = sm.getDefaultSensor(sensorType(type));
            if (s == null) {
                reply(web, reqId, false, err("设备没有这个传感器: " + type));
                return;
            }
            stopWatch(reqId);
            final long[] last = {0};
            SensorEventListener l = new SensorEventListener() {
                @Override
                public void onSensorChanged(SensorEvent e) {
                    long now = SystemClock.elapsedRealtime();
                    if (now - last[0] < 90) return;
                    last[0] = now;
                    try {
                        JSONObject o = new JSONObject();
                        o.put("event", "data");
                        JSONArray v = new JSONArray();
                        for (float f : e.values) v.put((double) f);
                        o.put("values", v);
                        o.put("value", v.optDouble(0));
                        o.put("x", v.optDouble(0));
                        o.put("y", v.optDouble(1));
                        o.put("z", v.optDouble(2));
                        o.put("t", e.timestamp / 1000000L);
                        reply(web, reqId, true, o);
                    } catch (Exception ignored) {
                    }
                }

                @Override
                public void onAccuracyChanged(Sensor sensor, int accuracy) {
                }
            };
            sm.registerListener(l, s, SensorManager.SENSOR_DELAY_UI);
            watches.put(reqId, new Watch(l, s));
            JSONObject ack = new JSONObject();
            ack.put("event", "started");
            ack.put("type", type);
            ack.put("sensor", s.getName());
            ack.put("delayMs", 90);
            reply(web, reqId, true, ack);
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    private void stopWatch(String reqId) {
        Watch w = watches.remove(reqId);
        if (w != null && sm != null) {
            try {
                sm.unregisterListener(w.listener);
            } catch (Throwable ignored) {
            }
        }
    }

    // ---------------- 相机 / 文件 ----------------

    private void takePhoto(WebView web, String reqId) {
        try {
            File dir = new File(host.appDir(), "media");
            if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建 media 目录");
            File out = new File(dir, "photo-" + System.currentTimeMillis() + ".jpg");
            Intent i = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, contentUri(out));
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (i.resolveActivity(ctx.getPackageManager()) == null) {
                reply(web, reqId, false, err("手机上没有相机应用"));
                return;
            }
            int code = ++seq;
            Pending p = new Pending();
            p.web = web;
            p.reqId = reqId;
            p.kind = "camera";
            p.file = out;
            pending.put(code, p);
            host.startActivityForResult(i, code);
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    private void pickFile(WebView web, String reqId, JSONObject a) {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(a.optString("mime", "*/*"));
            int code = ++seq;
            Pending p = new Pending();
            p.web = web;
            p.reqId = reqId;
            p.kind = "pick";
            pending.put(code, p);
            host.startActivityForResult(i, code);
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    private void saveFile(WebView web, String reqId, JSONObject a) {
        try {
            String name = a.optString("name", "pocketmini-" + System.currentTimeMillis() + ".txt");
            byte[] data;
            if (a.has("base64")) {
                data = Base64.decode(a.optString("base64"), Base64.DEFAULT);
            } else if (a.has("text")) {
                data = a.optString("text").getBytes(StandardCharsets.UTF_8);
            } else if (a.has("path")) {
                File f = appFile(a.optString("path"));
                if (!f.isFile()) throw new Exception("找不到要保存的文件: " + a.optString("path"));
                data = AppStore.readBytes(f);
            } else {
                throw new Exception("save 需要 base64 / text / path 之一");
            }
            if (data.length > MAX_SAVE) throw new Exception("文件超过 32MB");
            final byte[] bytes = data;
            final String fname = name;
            host.runOnUi(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType(mimeOf(fname));
                    i.putExtra(Intent.EXTRA_TITLE, fname);
                    int code = ++seq;
                    Pending p = new Pending();
                    p.web = web;
                    p.reqId = reqId;
                    p.kind = "save";
                    p.name = fname;
                    p.bytes = bytes;
                    pending.put(code, p);
                    host.startActivityForResult(i, code);
                } catch (Throwable e) {
                    reply(web, reqId, false, err(String.valueOf(e.getMessage())));
                }
            });
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    private void shareFile(WebView web, String reqId, JSONObject a) {
        try {
            File f = appFile(a.optString("path"));
            if (!f.isFile()) throw new Exception("找不到文件: " + a.optString("path"));
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType(a.optString("mime", mimeOf(f.getName())));
            i.putExtra(Intent.EXTRA_STREAM, contentUri(f));
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            host.startActivity(Intent.createChooser(i, a.optString("title", "分享文件")));
            JSONObject o = new JSONObject();
            o.put("ok", true);
            reply(web, reqId, true, o);
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    // ---------------- 上传 ----------------

    private void upload(WebView web, String reqId, JSONObject a) {
        final String url = a.optString("url", "");
        final String path = a.optString("file", "");
        final String field = a.optString("field", "file");
        final String filename = a.optString("name", "");
        final String mime = a.optString("mime", "");
        final JSONObject fields = a.optJSONObject("fields");
        if (url.isEmpty()) {
            reply(web, reqId, false, err("缺少 url"));
            return;
        }
        new Thread(() -> {
            int status = 0;
            String body = "";
            try {
                File f = appFile(path);
                if (!f.isFile()) throw new Exception("找不到文件: " + path);
                if (f.length() > MAX_PICK) throw new Exception("文件超过 64MB");
                String boundary = "----PocketMiniBoundary" + System.currentTimeMillis();
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                OutputStream os = c.getOutputStream();
                if (fields != null) {
                    Iterator<String> it = fields.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + k
                                + "\"\r\n\r\n" + fields.optString(k) + "\r\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
                String fn = filename.isEmpty() ? f.getName() : filename;
                String ct = mime.isEmpty() ? mimeOf(fn) : mime;
                os.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field
                        + "\"; filename=\"" + fn + "\"\r\nContent-Type: " + ct + "\r\n\r\n")
                        .getBytes(StandardCharsets.UTF_8));
                FileInputStream in = new FileInputStream(f);
                try {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                } finally {
                    try { in.close(); } catch (Exception ignored) {}
                }
                os.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                os.flush();
                os.close();

                status = c.getResponseCode();
                InputStream is = status >= 400 ? c.getErrorStream() : c.getInputStream();
                if (is != null) {
                    byte[] b = AppStore.readAll(is);
                    is.close();
                    body = new String(b, StandardCharsets.UTF_8);
                    if (body.length() > 256 * 1024) body = body.substring(0, 256 * 1024);
                }
            } catch (Throwable e) {
                status = 0;
                body = String.valueOf(e.getMessage());
            }
            try {
                JSONObject o = new JSONObject();
                o.put("status", status);
                o.put("body", body);
                o.put("ok", status >= 200 && status < 300);
                reply(web, reqId, status > 0, o);
            } catch (Exception ignored) {
            }
        }, "mini-upload").start();
    }

    // ---------------- 通知 ----------------

    private static final String CHANNEL_ID = "miniapp";

    private void notify(WebView web, String reqId, JSONObject a) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) throw new Exception("没有通知服务");
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "小程序通知", NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("来自口袋小程序的通知");
                nm.createNotificationChannel(ch);
            }
            if (Build.VERSION.SDK_INT >= 33
                    && ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                requestPerms(web, reqId, new String[]{"android.permission.POST_NOTIFICATIONS"}, () -> {
                    if (ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) {
                        notify(web, reqId, a);
                    } else {
                        reply(web, reqId, false, err("通知权限被拒绝"));
                    }
                });
                return;
            }
            String title = a.optString("title", "小程序");
            String body = a.optString("body", "");
            int id = a.optInt("id", (int) (System.currentTimeMillis() % 100000));
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setAutoCancel(true);
            Intent open = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            if (open != null) {
                b.setContentIntent(PendingIntent.getActivity(ctx, 0, open,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            }
            nm.notify(id, b.build());
            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("id", id);
            reply(web, reqId, true, o);
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    // ---------------- 存储器 ----------------

    private File externalRoot() {
        return Environment.getExternalStorageDirectory();
    }

    private boolean storageGranted() {
        if (Build.VERSION.SDK_INT >= 30) {
            return Environment.isExternalStorageManager();
        }
        return ctx.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private JSONObject storageStatus() throws Exception {
        JSONObject o = new JSONObject();
        o.put("granted", storageGranted());
        o.put("sdk", Build.VERSION.SDK_INT);
        o.put("root", externalRoot().getAbsolutePath());
        o.put("allFiles", Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager());
        return o;
    }

    private void requestStorage(WebView web, String reqId) {
        try {
            if (storageGranted()) {
                reply(web, reqId, true, storageStatus());
                return;
            }
            if (Build.VERSION.SDK_INT >= 30) {
                JSONObject o = storageStatus();
                o.put("needSettings", true);
                reply(web, reqId, false, mergeErr(o, "需要到系统设置里授予「所有文件访问权限」"));
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + ctx.getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable ignored) {
                }
                return;
            }
            requestPerms(web, reqId, new String[]{
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    Manifest.permission.READ_EXTERNAL_STORAGE}, () -> {
                try {
                    if (storageGranted()) reply(web, reqId, true, storageStatus());
                    else reply(web, reqId, false, mergeErr(storageStatus(), "存储权限被拒绝"));
                } catch (Exception ignored) {
                }
            });
        } catch (Throwable e) {
            reply(web, reqId, false, err(String.valueOf(e.getMessage())));
        }
    }

    private File storagePath(String path) throws Exception {
        File root = externalRoot().getCanonicalFile();
        File f = new File(path == null || path.isEmpty() ? root.getAbsolutePath() : path).getCanonicalFile();
        if (!f.getPath().equals(root.getPath()) && !f.getPath().startsWith(root.getPath() + File.separator)) {
            throw new Exception("只能访问共享存储目录: " + root.getPath());
        }
        return f;
    }

    private JSONObject storageList(String path) throws Exception {
        if (!storageGranted()) throw new Exception("还没有存储权限，先调用 mini.storage.request()");
        File dir = storagePath(path);
        JSONArray arr = new JSONArray();
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) {
                JSONObject o = new JSONObject();
                o.put("name", k.getName());
                o.put("path", k.getAbsolutePath());
                o.put("dir", k.isDirectory());
                o.put("size", k.length());
                o.put("mtime", k.lastModified());
                arr.put(o);
            }
        }
        JSONObject res = new JSONObject();
        res.put("path", dir.getAbsolutePath());
        res.put("items", arr);
        return res;
    }

    private JSONObject storageRead(String path) throws Exception {
        if (!storageGranted()) throw new Exception("还没有存储权限，先调用 mini.storage.request()");
        File f = storagePath(path);
        if (!f.isFile()) throw new Exception("文件不存在: " + path);
        if (f.length() > MAX_PICK) throw new Exception("文件超过 64MB");
        JSONObject o = new JSONObject();
        o.put("path", f.getAbsolutePath());
        o.put("size", f.length());
        o.put("base64", Base64.encodeToString(AppStore.readBytes(f), Base64.NO_WRAP));
        return o;
    }

    private JSONObject storageWrite(JSONObject a) throws Exception {
        if (!storageGranted()) throw new Exception("还没有存储权限，先调用 mini.storage.request()");
        File f = storagePath(a.optString("path", ""));
        byte[] data;
        if (a.has("base64")) data = Base64.decode(a.optString("base64"), Base64.DEFAULT);
        else if (a.has("text")) data = a.optString("text").getBytes(StandardCharsets.UTF_8);
        else throw new Exception("write 需要 base64 或 text");
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new Exception("无法创建目录");
        OutputStream os = new FileOutputStream(f);
        try {
            os.write(data);
        } finally {
            try { os.close(); } catch (Exception ignored) {}
        }
        JSONObject o = new JSONObject();
        o.put("path", f.getAbsolutePath());
        o.put("bytes", data.length);
        return o;
    }

    private JSONObject storageDelete(String path) throws Exception {
        if (!storageGranted()) throw new Exception("还没有存储权限，先调用 mini.storage.request()");
        File f = storagePath(path);
        boolean ok = deleteRec(f);
        JSONObject o = new JSONObject();
        o.put("ok", ok);
        return o;
    }

    private JSONObject storageMkdir(String path) throws Exception {
        if (!storageGranted()) throw new Exception("还没有存储权限，先调用 mini.storage.request()");
        File f = storagePath(path);
        JSONObject o = new JSONObject();
        o.put("ok", f.isDirectory() || f.mkdirs());
        o.put("path", f.getAbsolutePath());
        return o;
    }

    private static boolean deleteRec(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        return f.delete();
    }

    // ---------------- 权限 ----------------

    private interface AfterPerm {
        void run();
    }

    private static final class PermWaiter {
        WebView web;
        String reqId;
        AfterPerm after;
    }

    private void requestPerms(WebView web, String reqId, String[] perms, AfterPerm after) {
        int code = ++permSeq;
        PermWaiter w = new PermWaiter();
        w.web = web;
        w.reqId = reqId;
        w.after = after;
        permWaiters.put(code, w);
        host.requestPermissions(perms, code);
    }

    public void onPermissionResult(int requestCode, String[] permissions, int[] grantResults) {
        PermWaiter w = permWaiters.remove(requestCode);
        if (w == null) return;
        boolean granted = grantResults.length > 0;
        for (int r : grantResults) if (r != PackageManager.PERMISSION_GRANTED) granted = false;
        try {
            if (granted) {
                if (w.after != null) w.after.run();
            } else {
                JSONObject o = new JSONObject();
                o.put("granted", false);
                reply(w.web, w.reqId, false, mergeErr(o, "权限被拒绝"));
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject mergeErr(JSONObject o, String msg) {
        try {
            o.put("error", msg);
        } catch (Exception ignored) {
        }
        return o;
    }

    // ---------------- 工具 ----------------

    private File appFile(String rel) throws Exception {
        File base = host.appDir();
        if (base == null) throw new Exception("没有正在运行的小程序");
        File f = new File(base, rel == null ? "" : rel).getCanonicalFile();
        if (!f.getPath().startsWith(base.getCanonicalPath() + File.separator)) throw new Exception("路径越界");
        return f;
    }

    public String contentUriFor(String relPath) {
        try {
            return contentUri(appFile(relPath)).toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private String rel(File f) {
        try {
            String base = host.appDir().getCanonicalPath() + File.separator;
            String p = f.getCanonicalPath();
            return p.startsWith(base) ? p.substring(base.length()) : f.getName();
        } catch (Exception e) {
            return f.getName();
        }
    }

    private Uri contentUri(File f) throws Exception {
        String base = ctx.getFilesDir().getCanonicalPath();
        String p = f.getCanonicalPath();
        if (!p.startsWith(base)) throw new Exception("文件不在应用目录内");
        return Uri.parse("content://" + AUTHORITY + p.substring(base.length()));
    }

    private String displayName(Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String n = c.getString(idx);
                    if (n != null && !n.isEmpty()) return n;
                }
            }
        } catch (Throwable ignored) {
        }
        String last = uri.getLastPathSegment();
        return last == null ? "file" : last;
    }

    private static String sanitize(String name) {
        String s = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_");
        return s.length() > 60 ? s.substring(s.length() - 60) : s;
    }

    static String mimeOf(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".txt") || n.endsWith(".md") || n.endsWith(".log")) return "text/plain";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".zip")) return "application/zip";
        return "application/octet-stream";
    }

    private static long copyLimited(InputStream in, OutputStream out, long limit) throws Exception {
        try {
            byte[] buf = new byte[32 * 1024];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) throw new Exception("文件超过限制");
                out.write(buf, 0, n);
            }
            out.flush();
            return total;
        } finally {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    private static JSONObject err(String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("error", msg == null ? "未知错误" : msg);
        } catch (Exception ignored) {
        }
        return o;
    }

    private void reply(WebView web, String reqId, boolean ok, JSONObject payload) {
        if (web == null) return;
        final String js = "window.__sysCb&&window.__sysCb(" + JSONObject.quote(reqId == null ? "" : reqId)
                + "," + ok + "," + JSONObject.quote(payload == null ? "{}" : payload.toString()) + ")";
        web.post(() -> {
            try {
                web.evaluateJavascript(js, null);
            } catch (Throwable ignored) {
            }
        });
    }
}
