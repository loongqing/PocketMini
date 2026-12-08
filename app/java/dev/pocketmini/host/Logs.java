package dev.pocketmini.host;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Iterator;
import java.util.Locale;

/** 全局日志环形缓冲，供 PC 端 agent 读取。 */
public final class Logs {
    private static final int MAX = 600;
    private final ArrayDeque<JSONObject> queue = new ArrayDeque<>();
    private final SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    public synchronized void add(String app, String level, String msg) {
        String text = msg == null ? "" : msg;
        if (text.length() > 4000) text = text.substring(0, 4000);
        try {
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("time", fmt.format(new Date()));
            o.put("app", app == null ? "" : app);
            o.put("level", level == null ? "INFO" : level);
            o.put("msg", text);
            queue.addLast(o);
            while (queue.size() > MAX) queue.removeFirst();
        } catch (Throwable ignored) {
        }
        android.util.Log.println(android.util.Log.INFO, "PocketMini",
                (app == null ? "-" : app) + " " + level + ": " + text);
    }

    public synchronized JSONArray list(int limit) {
        int n = Math.max(1, limit);
        JSONArray picked = new JSONArray();
        Iterator<JSONObject> it = queue.descendingIterator();
        while (it.hasNext() && picked.length() < n) picked.put(it.next());
        JSONArray out = new JSONArray();
        for (int i = picked.length() - 1; i >= 0; i--) out.put(picked.opt(i));
        return out;
    }
}
