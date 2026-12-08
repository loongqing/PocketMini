package dev.pocketmini.host;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 小程序的本地 SQLite。
 *
 * 每个小程序只能打开自己 apps/<id>/ 里的 .db 文件（AppStore.resolve 做 canonical 校验），
 * 会话按「句柄 -> 所属 app」记账，别的 app 拿到句柄也用不了。
 * 查询结果行数 / 单字段长度都有上限，避免一次把内存打爆。
 */
public final class MiniDb {
    private static final int MAX_ROWS = 5000;
    private static final int MAX_TEXT = 64 * 1024;

    private final AppStore store;
    private final Map<Integer, Session> sessions = new HashMap<>();
    private int nextId = 1;

    public MiniDb(AppStore store) {
        this.store = store;
    }

    private static final class Session {
        SQLiteDatabase db;
        String appId;
        String path;
    }

    public synchronized JSONObject open(String appId, String rel, boolean readOnly) throws Exception {
        if (appId == null) throw new Exception("没有正在运行的小程序");
        File f = store.file(appId, rel);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) throw new Exception("无法创建目录");
        if (readOnly && !f.isFile()) throw new Exception("数据库不存在: " + rel);
        int flags = readOnly
                ? SQLiteDatabase.OPEN_READONLY
                : SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.CREATE_IF_NECESSARY;
        SQLiteDatabase db = SQLiteDatabase.openDatabase(f.getAbsolutePath(), null, flags);
        int id = nextId++;
        Session s = new Session();
        s.db = db;
        s.appId = appId;
        s.path = rel;
        sessions.put(id, s);

        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("id", id);
        o.put("path", rel);
        o.put("readOnly", readOnly);
        o.put("version", db.getVersion());
        return o;
    }

    public synchronized JSONObject query(String appId, int id, String sql, JSONArray params) throws Exception {
        SQLiteDatabase db = db(appId, id);
        Cursor c = db.rawQuery(sql, stringArgs(params));
        try {
            JSONArray rows = new JSONArray();
            String[] cols = c.getColumnNames();
            int n = 0;
            while (c.moveToNext() && n < MAX_ROWS) {
                JSONObject row = new JSONObject();
                for (int i = 0; i < cols.length; i++) {
                    switch (c.getType(i)) {
                        case Cursor.FIELD_TYPE_NULL:
                            row.put(cols[i], JSONObject.NULL);
                            break;
                        case Cursor.FIELD_TYPE_INTEGER:
                            row.put(cols[i], c.getLong(i));
                            break;
                        case Cursor.FIELD_TYPE_FLOAT:
                            row.put(cols[i], c.getDouble(i));
                            break;
                        case Cursor.FIELD_TYPE_BLOB:
                            row.put(cols[i], Base64.encodeToString(c.getBlob(i), Base64.NO_WRAP));
                            break;
                        default:
                            String t = c.getString(i);
                            if (t != null && t.length() > MAX_TEXT) t = t.substring(0, MAX_TEXT);
                            row.put(cols[i], t == null ? JSONObject.NULL : t);
                    }
                }
                rows.put(row);
                n++;
            }
            JSONObject res = new JSONObject();
            res.put("ok", true);
            res.put("rows", rows);
            res.put("count", rows.length());
            res.put("truncated", n >= MAX_ROWS);
            return res;
        } finally {
            c.close();
        }
    }

    public synchronized JSONObject exec(String appId, int id, String sql, JSONArray params) throws Exception {
        SQLiteDatabase db = db(appId, id);
        db.execSQL(sql, objectArgs(params));
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("changes", scalarLong(db, "SELECT changes()"));
        res.put("lastId", scalarLong(db, "SELECT last_insert_rowid()"));
        return res;
    }

    public synchronized JSONObject tables(String appId, int id) throws Exception {
        JSONObject q = query(appId, id,
                "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name",
                new JSONArray());
        JSONArray rows = q.optJSONArray("rows");
        JSONArray out = new JSONArray();
        for (int i = 0; rows != null && i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r != null) out.put(r.optString("name"));
        }
        JSONObject res = new JSONObject();
        res.put("ok", true);
        res.put("tables", out);
        return res;
    }

    public synchronized void close(String appId, int id) {
        Session s = sessions.get(id);
        if (s == null || (appId != null && !appId.equals(s.appId))) return;
        sessions.remove(id);
        try {
            s.db.close();
        } catch (Throwable ignored) {
        }
    }

    public synchronized void closeApp(String appId) {
        Iterator<Map.Entry<Integer, Session>> it = sessions.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Session> e = it.next();
            if (appId == null || appId.equals(e.getValue().appId)) {
                try {
                    e.getValue().db.close();
                } catch (Throwable ignored) {
                }
                it.remove();
            }
        }
    }

    public synchronized void closeAll() {
        closeApp(null);
    }

    // ---------------- 内部 ----------------

    private SQLiteDatabase db(String appId, int id) throws Exception {
        Session s = sessions.get(id);
        if (s == null) throw new Exception("数据库句柄无效（可能已关闭）");
        if (appId == null || !appId.equals(s.appId)) throw new Exception("这个数据库不属于当前小程序");
        return s.db;
    }

    /** rawQuery 只收 String[]；SQLite 会按列亲和性做转换。 */
    private static String[] stringArgs(JSONArray params) {
        if (params == null) return null;
        String[] out = new String[params.length()];
        for (int i = 0; i < params.length(); i++) {
            Object v = params.opt(i);
            out[i] = (v == null || v == JSONObject.NULL) ? null : String.valueOf(v);
        }
        return out;
    }

    /** execSQL 支持 Object[]，保留数字/布尔/空值的类型。 */
    private static Object[] objectArgs(JSONArray params) {
        if (params == null) return null;
        Object[] out = new Object[params.length()];
        for (int i = 0; i < params.length(); i++) {
            Object v = params.opt(i);
            if (v == null || v == JSONObject.NULL) out[i] = null;
            else if (v instanceof Integer || v instanceof Long) out[i] = ((Number) v).longValue();
            else if (v instanceof Double || v instanceof Float) out[i] = ((Number) v).doubleValue();
            else if (v instanceof Boolean) out[i] = ((Boolean) v) ? 1L : 0L;
            else out[i] = String.valueOf(v);
        }
        return out;
    }

    private static long scalarLong(SQLiteDatabase db, String sql) {
        Cursor c = null;
        try {
            c = db.rawQuery(sql, null);
            if (c.moveToFirst()) return c.getLong(0);
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }
        return 0;
    }
}
