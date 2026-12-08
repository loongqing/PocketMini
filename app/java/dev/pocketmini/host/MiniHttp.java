package dev.pocketmini.host;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 极简 HTTP/1.1 服务器（每连接一请求，Connection: close）。
 * Android 没有 com.sun.net.httpserver，所以自己写一个够用的。
 */
public final class MiniHttp {
    public interface Handler {
        Resp handle(Req r) throws Exception;
    }

    public static final class Req {
        public String method = "GET";
        public String path = "/";
        public String query = "";
        public final Map<String, String> headers = new HashMap<>();
        public byte[] body = new byte[0];

        public String text() {
            return new String(body, StandardCharsets.UTF_8);
        }

        public String header(String k) {
            return headers.get(k.toLowerCase(Locale.ROOT));
        }
    }

    public static final class Resp {
        public int code = 200;
        public String type = "application/json; charset=utf-8";
        public byte[] body = new byte[0];

        public static Resp of(int code, String body, String type) {
            Resp r = new Resp();
            r.code = code;
            r.type = type;
            r.body = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            return r;
        }

        public static Resp json(String body) {
            return of(200, body, "application/json; charset=utf-8");
        }

        public static Resp error(int code, String msg) {
            String safe = msg == null ? "error" : msg.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
            return of(code, "{\"ok\":false,\"error\":\"" + safe + "\"}", "application/json; charset=utf-8");
        }
    }

    private final Handler handler;
    private final ExecutorService pool = Executors.newFixedThreadPool(8);
    private ServerSocket server;
    private volatile boolean running;
    private int port;

    public MiniHttp(Handler handler) {
        this.handler = handler;
    }

    public int getPort() {
        return port;
    }

    public int start(int preferred) throws IOException {
        IOException last = null;
        for (int p = preferred; p < preferred + 20; p++) {
            try {
                ServerSocket s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress("0.0.0.0", p));
                server = s;
                port = p;
                break;
            } catch (IOException e) {
                last = e;
            }
        }
        if (server == null) throw last == null ? new IOException("bind failed") : last;
        running = true;
        Thread t = new Thread(this::acceptLoop, "mini-http-accept");
        t.setDaemon(true);
        t.start();
        return port;
    }

    public void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (IOException ignored) {
        }
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                final Socket sock = server.accept();
                pool.execute(() -> handle(sock));
            } catch (Throwable e) {
                if (!running) return;
            }
        }
    }

    private void handle(Socket sock) {
        try (Socket s = sock) {
            s.setSoTimeout(20000);
            s.setTcpNoDelay(true);
            InputStream in = s.getInputStream();
            String line = readLine(in, 8192);
            if (line == null || line.isEmpty()) return;
            String[] parts = line.split(" ");
            Req r = new Req();
            if (parts.length >= 2) {
                r.method = parts[0].toUpperCase(Locale.ROOT);
                r.path = parts[1];
            }
            int qi = r.path.indexOf('?');
            if (qi >= 0) {
                r.query = r.path.substring(qi + 1);
                r.path = r.path.substring(0, qi);
            }
            String h;
            while ((h = readLine(in, 8192)) != null && !h.isEmpty()) {
                int i = h.indexOf(':');
                if (i > 0) {
                    r.headers.put(h.substring(0, i).trim().toLowerCase(Locale.ROOT), h.substring(i + 1).trim());
                }
            }
            int len = 0;
            try {
                len = Integer.parseInt(String.valueOf(r.headers.get("content-length")).trim());
            } catch (Exception ignored) {
            }
            if (len > 0) {
                if (len > 64 * 1024 * 1024) {
                    write(s, Resp.error(413, "body too large"));
                    return;
                }
                byte[] buf = new byte[len];
                int off = 0;
                while (off < len) {
                    int n = in.read(buf, off, len - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off < len) {
                    byte[] cut = new byte[off];
                    System.arraycopy(buf, 0, cut, 0, off);
                    buf = cut;
                }
                r.body = buf;
            }
            Resp resp;
            try {
                resp = handler.handle(r);
            } catch (Throwable e) {
                resp = Resp.error(500, String.valueOf(e));
            }
            if (resp == null) resp = Resp.error(404, "not found");
            write(s, resp);
        } catch (Throwable ignored) {
        }
    }

    private static void write(Socket s, Resp r) throws IOException {
        OutputStream out = s.getOutputStream();
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(r.code).append(' ').append(reason(r.code)).append("\r\n");
        sb.append("Content-Type: ").append(r.type).append("\r\n");
        sb.append("Content-Length: ").append(r.body.length).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Headers: *\r\n");
        sb.append("Access-Control-Allow-Methods: GET,POST,DELETE,OPTIONS\r\n");
        sb.append("Cache-Control: no-store\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.write(r.body);
        out.flush();
    }

    private static String reason(int code) {
        switch (code) {
            case 200: return "OK";
            case 201: return "Created";
            case 202: return "Accepted";
            case 204: return "No Content";
            case 400: return "Bad Request";
            case 404: return "Not Found";
            case 405: return "Method Not Allowed";
            case 413: return "Payload Too Large";
            case 500: return "Internal Server Error";
            default: return "Status";
        }
    }

    private static String readLine(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') buf.write(c);
            if (buf.size() > max) throw new IOException("header line too long");
        }
        if (c == -1 && buf.size() == 0) return null;
        return buf.toString("UTF-8");
    }
}
