package app.rixu.plan.exp;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * 本地 API（5.0.4 读写全，默认关）：
 * - 仅绑定 127.0.0.1:18765，不监听局域网/公网；无 TLS（仅回环）。
 *   云端工具够不到这个口（见接口说明中转方案），同机应用可直调。
 * - 必须带令牌：请求头 X-Rixu-Token 或 Authorization: Bearer <token>，
 *   无/错令牌一律 401。令牌经页面设置查看/轮换，勿外泄。
 * - 由后台守护前台服务（KeepAliveService）承载启停，守护关则 API 关。
 * - 查询读页面同步的快照文件 ext-snapshot.json（开启对外调用后页面
 *   空闲同步，响应带 at 时间；快照未就绪返回 503，不编数据）：
 *   GET /status /summary /tasks?date=&done=&q= /tasks/<id>
 *       /notes?cat=&q= /notes/<id> /habits /focus /log /snapshot
 * - 写入队交页面执行（前台立即、后台下次打开；删除软删进回收站）：
 *   POST /op {op,data}（op 见接口说明）
 *   POST /add-task /add-note /complete-task /delete-task /update-task
 *        /delete-note /update-note /check-habit /add-habit /delete-habit
 *        /focus /open
 * - 请求体上限 64KB，连接超时 5s，单线程顺序处理。
 */
public final class LocalApi {
    public static final int PORT = 18765;
    public static volatile boolean running = false;
    private static ServerSocket server;
    private static Thread thread;

    private LocalApi() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("rixu_native", Context.MODE_PRIVATE);
    }

    public static String ensureToken(Context ctx) {
        String t = prefs(ctx).getString("localApiToken", "");
        if (t == null || t.isEmpty()) t = rotateToken(ctx);
        return t;
    }

    public static String rotateToken(Context ctx) {
        byte[] buf = new byte[24];
        new SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder();
        for (byte b : buf) sb.append(String.format("%02x", b));
        String t = sb.toString();
        prefs(ctx).edit().putString("localApiToken", t).apply();
        return t;
    }

    public static synchronized void start(Context ctx) {
        if (running) return;
        if (!prefs(ctx).getBoolean("localApi", false)) return;
        final Context app = ctx.getApplicationContext();
        thread = new Thread(() -> serve(app), "rixu-localapi");
        thread.setDaemon(true);
        thread.start();
    }

    public static synchronized void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        server = null;
        thread = null;
    }

    private static void serve(Context ctx) {
        try {
            server = new ServerSocket(PORT, 8, InetAddress.getByName("127.0.0.1"));
            running = true;
            while (running) {
                Socket sock = null;
                try {
                    sock = server.accept();
                    handle(ctx, sock);
                } catch (Exception e) {
                    if (!running) break;
                } finally {
                    try { if (sock != null) sock.close(); } catch (Exception ignored) {}
                }
            }
        } catch (Exception e) {
            running = false;
        }
    }

    private static JSONObject snapshot(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "ext-snapshot.json");
            if (!f.exists() || f.length() == 0 || f.length() > 4000000) return null;
            byte[] b = new byte[(int) f.length()];
            try (FileInputStream in = new FileInputStream(f)) {
                int off = 0, n;
                while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            }
            return new JSONObject(new String(b, StandardCharsets.UTF_8));
        } catch (Exception e) { return null; }
    }

    private static String crashLog(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "crash.log");
            if (!f.exists()) return "";
            byte[] b = new byte[(int) Math.min(f.length(), 8000)];
            try (FileInputStream in = new FileInputStream(f)) {
                int n = in.read(b);
                return new String(b, 0, Math.max(0, n), StandardCharsets.UTF_8);
            }
        } catch (Exception e) { return ""; }
    }

    private static void handle(Context ctx, Socket sock) throws Exception {
        sock.setSoTimeout(5000);
        BufferedReader in = new BufferedReader(
                new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
        String line = in.readLine();
        if (line == null) return;
        String[] parts = line.split(" ");
        String method = parts.length > 0 ? parts[0] : "";
        String rawPath = parts.length > 1 ? parts[1] : "/";
        String path = rawPath;
        Map<String, String> query = new HashMap<>();
        int q = rawPath.indexOf('?');
        if (q >= 0) {
            path = rawPath.substring(0, q);
            for (String kv : rawPath.substring(q + 1).split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0) {
                    try {
                        query.put(URLDecoder.decode(kv.substring(0, eq), "UTF-8"),
                                URLDecoder.decode(kv.substring(eq + 1), "UTF-8"));
                    } catch (Exception ignored) {}
                }
            }
        }
        String token = "";
        int contentLength = 0;
        String header;
        while ((header = in.readLine()) != null && !header.isEmpty()) {
            String lower = header.toLowerCase(java.util.Locale.US);
            if (lower.startsWith("x-rixu-token:")) {
                token = header.substring(header.indexOf(':') + 1).trim();
            } else if (lower.startsWith("authorization:")) {
                String v = header.substring(header.indexOf(':') + 1).trim();
                if (v.toLowerCase(java.util.Locale.US).startsWith("bearer ")) token = v.substring(7).trim();
            } else if (lower.startsWith("content-length:")) {
                try { contentLength = Integer.parseInt(
                        header.substring(header.indexOf(':') + 1).trim()); } catch (Exception ignored) {}
            }
        }
        if (contentLength > 65536) {
            respond(sock, 413, "{\"ok\":false,\"error\":\"body too large\"}");
            return;
        }
        StringBuilder body = new StringBuilder();
        if (contentLength > 0) {
            char[] buf = new char[4096];
            int remain = contentLength;
            while (remain > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remain));
                if (n < 0) break;
                body.append(buf, 0, n);
                remain -= n;
            }
        }
        if (!prefs(ctx).getBoolean("localApi", false)) {
            respond(sock, 403, "{\"ok\":false,\"error\":\"local api disabled\"}");
            return;
        }
        String expected = ensureToken(ctx);
        boolean auth = !expected.isEmpty() && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
        if (!auth) {
            respond(sock, 401, "{\"ok\":false,\"error\":\"unauthorized\"}");
            return;
        }
        JSONObject req;
        try { req = body.length() == 0 ? new JSONObject() : new JSONObject(body.toString()); }
        catch (Exception e) {
            respond(sock, 400, "{\"ok\":false,\"error\":\"bad json\"}");
            return;
        }
        if ("GET".equals(method)) {
            handleGet(ctx, sock, path, query);
            return;
        }
        if (!"POST".equals(method)) {
            respond(sock, 405, "{\"ok\":false,\"error\":\"method not allowed\"}");
            return;
        }
        JSONObject o = new JSONObject();
        switch (path) {
            case "/op": {
                String op = cap(req.optString("op", ""), 60);
                if (op.isEmpty()) {
                    respond(sock, 400, "{\"ok\":false,\"error\":\"missing op\"}");
                    return;
                }
                o.put("op", op);
                o.put("data", req.optJSONObject("data") != null
                        ? req.optJSONObject("data") : new JSONObject());
                break;
            }
            case "/add-task": o.put("op", "task.create"); o.put("data", req); break;
            case "/complete-task": o.put("op", "task.done"); o.put("data", req); break;
            case "/delete-task": o.put("op", "task.delete"); o.put("data", req); break;
            case "/update-task": o.put("op", "task.update"); o.put("data", req); break;
            case "/add-note": o.put("op", "note.create"); o.put("data", req); break;
            case "/delete-note": o.put("op", "note.delete"); o.put("data", req); break;
            case "/update-note": o.put("op", "note.update"); o.put("data", req); break;
            case "/add-habit": o.put("op", "habit.create"); o.put("data", req); break;
            case "/delete-habit": o.put("op", "habit.delete"); o.put("data", req); break;
            case "/check-habit": o.put("op", "habit.check"); o.put("data", req); break;
            case "/focus": o.put("op", "focus.start"); o.put("data", req); break;
            case "/open":
                o.put("type", "open");
                o.put("page", cap(req.optString("page", "list"), 30));
                o.put("id", cap(req.optString("id", ""), 100));
                break;
            default:
                respond(sock, 404, "{\"ok\":false,\"error\":\"not found\"}");
                return;
        }
        enqueue(ctx, o);
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("queued", true);
        r.put("apply", "应用在前台立即执行，后台下次打开执行；查询快照可能稍滞后");
        respond(sock, 200, r.toString());
    }

    private static void handleGet(Context ctx, Socket sock, String path,
                                  Map<String, String> query) throws Exception {
        if ("/status".equals(path)) {
            JSONObject snap = snapshot(ctx);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            r.put("app", "日序手记");
            r.put("version", "5.0.5");
            r.put("api", "local");
            r.put("snapshotAt", snap == null ? "" : snap.optString("at", ""));
            if (snap != null && snap.optJSONObject("summary") != null)
                r.put("summary", snap.optJSONObject("summary"));
            respond(sock, 200, r.toString());
            return;
        }
        if ("/log".equals(path)) {
            JSONObject snap = snapshot(ctx);
            JSONObject r = new JSONObject();
            r.put("ok", true);
            r.put("native", crashLog(ctx));
            r.put("js", snap == null ? new JSONArray()
                    : snap.optJSONArray("crash") != null
                            ? snap.optJSONArray("crash") : new JSONArray());
            r.put("snapshotAt", snap == null ? "" : snap.optString("at", ""));
            respond(sock, 200, r.toString());
            return;
        }
        JSONObject snap = snapshot(ctx);
        if (snap == null) {
            respond(sock, 503, "{\"ok\":false,\"error\":\"snapshot not ready\","
                    + "\"hint\":\"打开日序并开启设置-对外调用，页面空闲时同步快照\"}");
            return;
        }
        JSONObject r = new JSONObject();
        r.put("ok", true);
        r.put("at", snap.optString("at", ""));
        switch (path) {
            case "/snapshot":
                respond(sock, 200, snap.toString());
                return;
            case "/summary":
                r.put("today", snap.optString("today", ""));
                r.put("summary", snap.optJSONObject("summary"));
                r.put("focus", snap.optJSONObject("focus"));
                break;
            case "/tasks":
                r.put("items", filter(snap.optJSONArray("tasks"), query,
                        new String[]{"date", "done", "q"}));
                break;
            case "/notes":
                r.put("items", filter(snap.optJSONArray("notes"), query,
                        new String[]{"cat", "q"}));
                break;
            case "/habits":
                r.put("items", snap.optJSONArray("habits"));
                break;
            case "/focus":
                r.put("focus", snap.optJSONObject("focus"));
                break;
            default:
                if (path.startsWith("/tasks/") || path.startsWith("/notes/")) {
                    String kind = path.startsWith("/tasks/") ? "tasks" : "notes";
                    String id = URLDecoder.decode(
                            path.substring(kind.length() + 2), "UTF-8");
                    JSONArray arr = snap.optJSONArray(kind);
                    JSONObject found = null;
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject it = arr.optJSONObject(i);
                            if (it != null && id.equals(it.optString("id", ""))) {
                                found = it; break;
                            }
                        }
                    }
                    if (found == null) {
                        respond(sock, 404, "{\"ok\":false,\"error\":\"not found\"}");
                        return;
                    }
                    r.put("item", found);
                    break;
                }
                respond(sock, 404, "{\"ok\":false,\"error\":\"not found\"}");
                return;
        }
        respond(sock, 200, r.toString());
    }

    private static JSONArray filter(JSONArray arr, Map<String, String> query,
                                    String[] keys) throws Exception {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            boolean ok = true;
            for (String k : keys) {
                String want = query.get(k);
                if (want == null || want.isEmpty()) continue;
                if ("q".equals(k)) {
                    String hay = it.optString("title", "") + " "
                            + it.optString("notes", "") + " " + it.optString("raw", "");
                    if (!hay.contains(want)) ok = false;
                } else if ("done".equals(k)) {
                    if (it.optBoolean("done", false) != Boolean.parseBoolean(want)) ok = false;
                } else if (!want.equals(it.optString(k, ""))) {
                    ok = false;
                }
            }
            if (ok) out.put(it);
        }
        return out;
    }

    /** 与深链/分享同一外部队列（externalQueue），页面 rixu.externalpull 拉取。 */
    private static void enqueue(Context ctx, JSONObject o) {
        try {
            SharedPreferences p = prefs(ctx);
            JSONArray arr;
            try { arr = new JSONArray(p.getString("externalQueue", "[]")); }
            catch (Exception e) { arr = new JSONArray(); }
            o.put("at", System.currentTimeMillis());
            o.put("source", "localapi");
            arr.put(o);
            while (arr.length() > 50) arr.remove(0);
            p.edit().putString("externalQueue", arr.toString()).apply();
            if (MainActivity.instance != null) MainActivity.instance.applyPendingNow();
        } catch (Exception ignored) {}
    }

    private static String cap(String v, int max) {
        if (v == null) return "";
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static void respond(Socket sock, int code, String json) {
        try {
            OutputStream out = sock.getOutputStream();
            String head = "HTTP/1.1 " + code + " OK\r\n"
                    + "Content-Type: application/json; charset=utf-8\r\n"
                    + "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(head.getBytes(StandardCharsets.UTF_8));
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Exception ignored) {}
    }
}
