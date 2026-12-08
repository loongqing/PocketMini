package dev.pocketmini.host;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.util.Locale;

/** 小程序仓库：apps/&lt;id&gt;/ 下的文件、清单、键值存储。 */
public final class AppStore {
    private final Context ctx;
    private final File root;
    private final AssetManager assets;

    public AppStore(Context c) {
        ctx = c.getApplicationContext();
        assets = ctx.getAssets();
        root = new File(ctx.getFilesDir(), "apps");
        if (!root.exists()) root.mkdirs();
    }

    public static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9][a-z0-9._-]{0,40}");
    }

    public File dir(String id) {
        return new File(root, id);
    }

    public JSONObject manifest(String id) {
        if (!validId(id)) return null;
        File f = new File(dir(id), "mini.json");
        if (!f.isFile()) return null;
        try {
            return new JSONObject(readText(f));
        } catch (Exception e) {
            return null;
        }
    }

    public JSONArray list() {
        JSONArray out = new JSONArray();
        File[] kids = root.listFiles();
        if (kids == null) return out;
        Arrays.sort(kids, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareTo(b.getName());
            }
        });
        for (File d : kids) {
            if (!d.isDirectory() || d.getName().startsWith(".")) continue;
            JSONObject m = manifest(d.getName());
            if (m == null) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("id", d.getName());
                o.put("name", m.optString("name", d.getName()));
                o.put("version", m.optString("version", "0.0.0"));
                o.put("description", m.optString("description", ""));
                o.put("icon", iconDataUri(d, m));
                o.put("builtin", m.optBoolean("builtin", false));
                out.put(o);
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private String iconDataUri(File d, JSONObject m) {
        String name = m.optString("icon", "icon.svg");
        File f = new File(d, name);
        if (!f.isFile()) return "";
        try {
            byte[] b = readBytes(f);
            if (b.length > 512 * 1024) return "";
            String lower = name.toLowerCase(Locale.ROOT);
            String mime = lower.endsWith(".png") ? "image/png"
                    : lower.endsWith(".jpg") || lower.endsWith(".jpeg") ? "image/jpeg"
                    : lower.endsWith(".webp") ? "image/webp"
                    : "image/svg+xml";
            return "data:" + mime + ";base64," + Base64.encodeToString(b, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    /** pkg = {id?, manifest:{...}, files:{rel: content}, encoding:"utf8"|"base64"} */
    public JSONObject install(JSONObject pkg) throws Exception {
        JSONObject mf = pkg.optJSONObject("manifest");
        if (mf == null) mf = new JSONObject();
        String id = pkg.optString("id", "").trim().toLowerCase(Locale.ROOT);
        if (id.isEmpty()) id = mf.optString("id", "").trim().toLowerCase(Locale.ROOT);
        if (!validId(id)) throw new Exception("小程序 id 非法（小写字母/数字/.-_，最长 41 位）");

        JSONObject files = pkg.optJSONObject("files");
        if (files == null || files.length() == 0) throw new Exception("files 不能为空");

        boolean b64 = "base64".equalsIgnoreCase(pkg.optString("encoding", "utf8"));
        File tmp = new File(root, ".incoming-" + id);
        deleteRec(tmp);
        if (!tmp.mkdirs()) throw new Exception("无法创建临时目录");

        long total = 0;
        int count = 0;
        Iterator<String> it = files.keys();
        while (it.hasNext()) {
            String rel = it.next();
            if (!safeRel(rel)) throw new Exception("非法文件路径: " + rel);
            String v = files.optString(rel, "");
            byte[] data = b64 ? Base64.decode(v, Base64.DEFAULT) : v.getBytes(StandardCharsets.UTF_8);
            total += data.length;
            if (total > 48L * 1024 * 1024) throw new Exception("小程序包超过 48MB");
            File out = new File(tmp, rel);
            File parent = out.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) throw new Exception("无法创建目录: " + rel);
            writeBytes(out, data);
            count++;
        }

        JSONObject finalManifest = new JSONObject();
        File mfFile = new File(tmp, "mini.json");
        if (mfFile.isFile()) {
            try {
                finalManifest = new JSONObject(readText(mfFile));
            } catch (Exception ignored) {
            }
        }
        Iterator<String> ks = mf.keys();
        while (ks.hasNext()) {
            String k = ks.next();
            finalManifest.put(k, mf.get(k));
        }
        finalManifest.put("id", id);
        if (!finalManifest.has("name")) finalManifest.put("name", id);
        if (!finalManifest.has("version")) finalManifest.put("version", "1.0.0");
        if (!finalManifest.has("entry")) finalManifest.put("entry", "index.html");
        if (!finalManifest.has("backend")) finalManifest.put("backend", "app.js");
        writeBytes(mfFile, finalManifest.toString(2).getBytes(StandardCharsets.UTF_8));

        copyBridge(tmp);
        File target = dir(id);
        deleteRec(target);
        if (!tmp.renameTo(target)) throw new Exception("安装失败：无法写入 apps/" + id);

        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("id", id);
        res.put("name", finalManifest.optString("name"));
        res.put("version", finalManifest.optString("version"));
        res.put("files", count);
        res.put("bytes", total);
        return res;
    }

    public void delete(String id) {
        if (!validId(id)) return;
        deleteRec(dir(id));
    }

    /** 首次启动时把 assets/builtin/* 装进用户目录。 */
    public void seedBuiltins() {
        String[] names;
        try {
            names = assets.list("builtin");
        } catch (IOException e) {
            return;
        }
        if (names == null) return;
        for (String n : names) {
            if (n.startsWith("_") || !validId(n)) continue;
            if (dir(n).exists()) continue;
            try {
                installFromAssets("builtin/" + n, n);
            } catch (Exception e) {
                android.util.Log.e("PocketMini", "seed builtin " + n + " failed: " + e);
            }
        }
    }

    private void installFromAssets(String prefix, String id) throws IOException {
        File tmp = new File(root, ".incoming-" + id);
        deleteRec(tmp);
        if (!tmp.mkdirs()) throw new IOException("mkdir failed");
        copyAssetDir(prefix, tmp);
        if (!new File(tmp, "mini.json").isFile()) throw new IOException("builtin missing mini.json");
        copyBridge(tmp);
        File target = dir(id);
        deleteRec(target);
        if (!tmp.renameTo(target)) throw new IOException("rename failed");
    }

    private void copyAssetDir(String prefix, File out) throws IOException {
        String[] kids = assets.list(prefix);
        if (kids == null || kids.length == 0) {
            InputStream in = null;
            try {
                in = assets.open(prefix);
                writeBytes(out, readAll(in));
            } finally {
                if (in != null) try { in.close(); } catch (IOException ignored) {}
            }
            return;
        }
        if (!out.exists() && !out.mkdirs()) throw new IOException("mkdir " + out);
        for (String k : kids) copyAssetDir(prefix + "/" + k, new File(out, k));
    }

    private void copyBridge(File appDir) {
        File f = new File(appDir, "_bridge.js");
        if (f.exists()) return;
        InputStream in = null;
        try {
            in = assets.open("bridge/_bridge.js");
            writeBytes(f, readAll(in));
        } catch (Exception ignored) {
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) {}
        }
    }

    /** 体积统计（不含路径以外的东西）。 */
    public JSONObject stats(String id) {
        if (manifest(id) == null) return null;
        long[] acc = new long[]{0, 0};
        walk(dir(id), acc);
        JSONObject o = new JSONObject();
        try {
            JSONObject m = manifest(id);
            o.put("id", id);
            o.put("name", m.optString("name", id));
            o.put("version", m.optString("version", "1.0.0"));
            o.put("description", m.optString("description", ""));
            o.put("bytes", acc[0]);
            o.put("files", acc[1]);
            o.put("path", dir(id).getAbsolutePath());
        } catch (Exception ignored) {
        }
        return o;
    }

    private void walk(File f, long[] acc) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) walk(k, acc);
        } else {
            acc[0] += f.length();
            acc[1]++;
        }
    }

    /** 导出成 pmpkg（就是 zip）：只打包代码与清单，不含 data/ media/。 */
    public File exportPackage(String id) throws Exception {
        JSONObject m = manifest(id);
        if (m == null) throw new Exception("找不到小程序: " + id);
        String version = m.optString("version", "1.0.0").replaceAll("[^0-9A-Za-z._-]", "_");
        File out = new File(ctx.getCacheDir(), id + "-" + version + ".pmpkg");
        deleteRec(out);
        ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out));
        try {
            writeZip(zos, dir(id), "");
        } finally {
            try { zos.close(); } catch (IOException ignored) {}
        }
        return out;
    }

    private void writeZip(ZipOutputStream zos, File base, String rel) throws IOException {
        File[] kids = base.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (rel.isEmpty() && (k.getName().equals("data") || k.getName().equals("media") || k.getName().startsWith("."))) continue;
            if (k.getName().equals("_bridge.js")) continue;
            String r = rel.isEmpty() ? k.getName() : rel + "/" + k.getName();
            if (k.isDirectory()) {
                writeZip(zos, k, r);
            } else {
                zos.putNextEntry(new ZipEntry(r));
                zos.write(readBytes(k));
                zos.closeEntry();
            }
        }
    }

    /** 从 pmpkg/zip 导入，覆盖同 id。 */
    public JSONObject importPackage(InputStream in) throws Exception {
        File tmp = new File(root, ".import-" + System.currentTimeMillis());
        if (!tmp.mkdirs()) throw new Exception("无法创建临时目录");
        long total = 0;
        ZipInputStream zis = new ZipInputStream(in);
        try {
            ZipEntry e;
            byte[] buf = new byte[32 * 1024];
            while ((e = zis.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.endsWith("/")) continue;
                if (!safeRel(name)) throw new Exception("压缩包里有非法路径: " + name);
                File f = new File(tmp, name);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists() && !parent.mkdirs()) throw new Exception("无法创建目录");
                FileOutputStream os = new FileOutputStream(f);
                try {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        total += n;
                        if (total > 96L * 1024 * 1024) throw new Exception("压缩包超过 96MB");
                        os.write(buf, 0, n);
                    }
                } finally {
                    try { os.close(); } catch (IOException ignored) {}
                }
            }
        } finally {
            try { zis.close(); } catch (IOException ignored) {}
        }

        File rootDir = tmp;
        if (!new File(rootDir, "mini.json").isFile()) {
            File[] kids = rootDir.listFiles();
            if (kids != null && kids.length == 1 && kids[0].isDirectory() && new File(kids[0], "mini.json").isFile()) {
                rootDir = kids[0];
            }
        }
        File mf = new File(rootDir, "mini.json");
        if (!mf.isFile()) {
            deleteRec(tmp);
            throw new Exception("压缩包里没有 mini.json");
        }
        JSONObject m;
        try {
            m = new JSONObject(readText(mf));
        } catch (Exception e) {
            deleteRec(tmp);
            throw new Exception("mini.json 不是合法 JSON");
        }
        String id = m.optString("id", "").trim().toLowerCase(Locale.ROOT);
        if (!validId(id)) {
            deleteRec(tmp);
            throw new Exception("mini.json 的 id 非法（需要小写字母/数字/.-_）");
        }
        copyBridge(rootDir);
        File target = dir(id);
        deleteRec(target);
        if (!rootDir.renameTo(target)) {
            deleteRec(tmp);
            throw new Exception("安装失败：无法写入 apps/" + id);
        }
        if (!rootDir.equals(tmp)) deleteRec(tmp);

        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("id", id);
        res.put("name", m.optString("name", id));
        res.put("version", m.optString("version", "1.0.0"));
        res.put("bytes", total);
        return res;
    }

    // ---- 沙箱文件系统 ----

    private File resolve(String id, String rel) throws IOException {
        if (!validId(id)) throw new IOException("无效小程序 id");
        File base = dir(id).getCanonicalFile();
        File f = new File(base, rel == null ? "" : rel).getCanonicalFile();
        String bp = base.getPath();
        if (!f.getPath().equals(bp) && !f.getPath().startsWith(bp + File.separator)) {
            throw new IOException("路径越界: " + rel);
        }
        return f;
    }

    public String read(String id, String rel) {
        try {
            File f = resolve(id, rel);
            if (!f.isFile()) return null;
            return readText(f);
        } catch (Exception e) {
            return null;
        }
    }

    public boolean write(String id, String rel, String data) {
        try {
            File f = resolve(id, rel);
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            writeBytes(f, (data == null ? "" : data).getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public String listDir(String id, String rel) {
        JSONArray a = new JSONArray();
        try {
            File f = resolve(id, rel);
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    JSONObject o = new JSONObject();
                    o.put("name", k.getName());
                    o.put("dir", k.isDirectory());
                    o.put("size", k.length());
                    a.put(o);
                }
            }
        } catch (Exception ignored) {
        }
        return a.toString();
    }

    public boolean remove(String id, String rel) {
        try {
            return deleteRec(resolve(id, rel));
        } catch (Exception e) {
            return false;
        }
    }

    public boolean exists(String id, String rel) {
        try {
            return resolve(id, rel).exists();
        } catch (Exception e) {
            return false;
        }
    }

    public String readBase64(String id, String rel) {
        try {
            File f = resolve(id, rel);
            if (!f.isFile() || f.length() > 64 * 1024 * 1024) return null;
            return Base64.encodeToString(readBytes(f), Base64.NO_WRAP);
        } catch (Exception e) {
            return null;
        }
    }

    public boolean writeBase64(String id, String rel, String b64) {
        try {
            File f = resolve(id, rel);
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            writeBytes(f, Base64.decode(b64, Base64.DEFAULT));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 给 MiniDb 用：解析到沙箱内的真实文件。 */
    public File file(String id, String rel) throws IOException {
        return resolve(id, rel);
    }

    public String stat(String id, String rel) {
        try {
            File f = resolve(id, rel);
            if (!f.exists()) return null;
            JSONObject o = new JSONObject();
            o.put("path", rel);
            o.put("name", f.getName());
            o.put("dir", f.isDirectory());
            o.put("size", f.isDirectory() ? 0 : f.length());
            o.put("mtime", f.lastModified());
            return o.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public boolean mkdir(String id, String rel) {
        try {
            File f = resolve(id, rel);
            return f.isDirectory() || f.mkdirs();
        } catch (Exception e) {
            return false;
        }
    }

    public boolean rename(String id, String from, String to) {
        try {
            File a = resolve(id, from);
            File b = resolve(id, to);
            if (!a.exists()) return false;
            File p = b.getParentFile();
            if (p != null && !p.exists() && !p.mkdirs()) return false;
            return a.renameTo(b);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean copy(String id, String from, String to) {
        try {
            File a = resolve(id, from);
            File b = resolve(id, to);
            if (!a.isFile()) return false;
            if (a.length() > 64L * 1024 * 1024) return false;
            File p = b.getParentFile();
            if (p != null && !p.exists() && !p.mkdirs()) return false;
            writeBytes(b, readBytes(a));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public boolean append(String id, String rel, String text) {
        try {
            File f = resolve(id, rel);
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            FileOutputStream out = new FileOutputStream(f, true);
            try {
                out.write((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            } finally {
                try { out.close(); } catch (IOException ignored) {}
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- 键值存储 ----

    private JSONObject kvFile(String id) {
        try {
            File f = new File(dir(id), "data/kv.json");
            if (!f.isFile()) return new JSONObject();
            return new JSONObject(readText(f));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public String kvGet(String id, String k) {
        if (id == null || k == null) return "";
        return kvFile(id).optString(k, "");
    }

    public void kvSet(String id, String k, String v) {
        if (id == null || k == null) return;
        try {
            JSONObject o = kvFile(id);
            o.put(k, v == null ? "" : v);
            File f = new File(dir(id), "data/kv.json");
            File p = f.getParentFile();
            if (p != null && !p.exists()) p.mkdirs();
            writeBytes(f, o.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
    }

    // ---- 工具 ----

    static boolean safeRel(String rel) {
        if (rel == null || rel.isEmpty() || rel.length() > 240) return false;
        if (rel.startsWith("/") || rel.contains("\\")) return false;
        for (String part : rel.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    static String readText(File f) throws IOException {
        return new String(readBytes(f), StandardCharsets.UTF_8);
    }

    static byte[] readBytes(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            return readAll(in);
        } finally {
            try { in.close(); } catch (IOException ignored) {}
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static void writeBytes(File f, byte[] data) throws IOException {
        File p = f.getParentFile();
        if (p != null && !p.exists()) p.mkdirs();
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(data);
        } finally {
            try { out.close(); } catch (IOException ignored) {}
        }
    }

    static boolean deleteRec(File f) {
        if (f == null || !f.exists()) return true;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRec(k);
        }
        return f.delete();
    }
}
