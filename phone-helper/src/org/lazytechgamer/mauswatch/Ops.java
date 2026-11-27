package org.lazytechgamer.mauswatch;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The only things the watch may ask for over the phone's paired session, each mapped to one fixed chat route:
 *   bots       GET  /api/bots?messages=0            (compacted: names, busy, the person's own recent threads)
 *   messages   GET  /api/threads/{t}/messages        (typed text only: what the person said and what the bot answered)
 *   job        GET  /api/threads/{t}/job             (is the bot still answering)
 *   newThread  POST /api/bots/{b}/tasks              (select:false, so the bot's open conversation doesn't switch)
 *   send       POST /api/bots/{b}/messages           (text + threadId + sendId: a retried send is never posted twice)
 * The watch never sees the session token, and can't name any other route, method or host.
 * Threads another bot opened are left out, so no bot-to-bot conversation reaches the watch.
 */
final class Ops {
    static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,80}");
    static final Pattern SEND_ID = Pattern.compile("[A-Za-z0-9_-]{16,80}");
    static final String START_BOT = Config.START_BOT_ID;   // listed first; may be empty
    private static final int OUT_MAX = 80 * 1024, READ_MAX = 6 * 1024 * 1024, MAX_TEXT = 4000;

    static JSONObject run(Context ctx, JSONObject req) throws Exception {
        String op = req.optString("op");
        Session s = new Session(ctx);
        if ("status".equals(op)) return new JSONObject().put("code", 200).put("paired", s.paired());
        String token = s.token();
        if (token == null) return new JSONObject().put("code", -2).put("error", "not paired");
        if ("messages".equals(op) || "job".equals(op) || "send".equals(op) || "newThread".equals(op)) {
            String bot = id(req, "bot");
            String thread = "newThread".equals(op) ? null : id(req, "thread");
            Http roster = http("GET", "/api/bots?messages=0", null, token, 30);
            if (roster.code != 200) return fail(roster);
            JSONArray visible = new JSONObject(roster.body).optJSONArray("bots");
            boolean allowed = false;
            for (int i = 0; visible != null && i < visible.length(); i++) {
                JSONObject b = visible.optJSONObject(i);
                if (b == null || !bot.equals(b.optString("id"))) continue;
                if (thread == null) { allowed = true; break; }
                JSONArray tasks = b.optJSONArray("tasks");
                for (int k = 0; tasks != null && k < tasks.length(); k++) {
                    JSONObject t = tasks.optJSONObject(k);
                    if (personal(t) && thread.equals(t.optString("threadId"))) { allowed = true; break; }
                }
                break;
            }
            if (!allowed) return new JSONObject().put("code", 403).put("error", "Conversation unavailable");
        }
        switch (op) {
            case "bots": {
                Http h = http("GET", "/api/bots?messages=0", null, token, 30);
                if (h.code != 200) return fail(h);
                return new JSONObject().put("code", 200).put("bots", compactBots(new JSONObject(h.body)));
            }
            case "messages": {
                String t = id(req, "thread");
                Http h = http("GET", "/api/threads/" + t + "/messages?limit=150", null, token, 30);
                if (h.code != 200) return fail(h);
                return new JSONObject().put("code", 200).put("thread", t).put("messages", compactMessages(new JSONObject(h.body)));
            }
            case "job": {
                String t = id(req, "thread");
                Http h = http("GET", "/api/threads/" + t + "/job", null, token, 20);
                if (h.code != 200) return fail(h);
                JSONObject j = new JSONObject(h.body), conv = j.optJSONObject("conversation");
                boolean busy = conv != null && (conv.optBoolean("busy") || conv.optBoolean("queued"));
                return new JSONObject().put("code", 200).put("busy", busy)
                        .put("activity", conv == null ? "" : clip(conv.optString("activity", ""), 80))
                        .put("state", clip(j.optString("state", ""), 40));
            }
            case "newThread": {
                String b = id(req, "bot");
                JSONObject body = new JSONObject().put("select", false).put("title", "From watch");
                Http h = http("POST", "/api/bots/" + b + "/tasks", body.toString(), token, 30);
                if (h.code != 201 && h.code != 200) return fail(h);
                JSONObject task = new JSONObject(h.body).optJSONObject("task");
                String t = task == null ? null : task.optString("threadId", null);
                if (t == null || !ID.matcher(t).matches()) return new JSONObject().put("code", 502).put("error", "no thread id");
                return new JSONObject().put("code", 200).put("bot", b).put("thread", t);
            }
            case "send": {
                String b = id(req, "bot"), t = id(req, "thread"), sid = req.optString("sendId");
                String text = req.optString("text").trim();
                if (!SEND_ID.matcher(sid).matches() || text.isEmpty() || text.length() > MAX_TEXT)
                    return new JSONObject().put("code", 400).put("error", "bad send");
                JSONObject body = new JSONObject().put("text", text).put("threadId", t).put("sendId", sid);
                Http h = http("POST", "/api/bots/" + b + "/messages", body.toString(), token, 40);
                if (h.code != 202 && h.code != 200) return fail(h);
                JSONObject j = new JSONObject(h.body), m = j.optJSONObject("message");
                return new JSONObject().put("code", 202).put("bot", b).put("thread", j.optString("threadId", t))
                        .put("queued", j.optBoolean("queued")).put("msgId", m == null ? "" : m.optString("id", ""))
                        .put("at", m == null ? 0 : m.optLong("at"));
            }
            default:
                return new JSONObject().put("code", 400).put("error", "unknown request");
        }
    }

    private static boolean personal(JSONObject task) {
        return task != null && !task.has("openedBy") && !task.has("closedBy") && !task.has("routineRunId");
    }

    private static String id(JSONObject req, String k) {
        String v = req.optString(k);
        if (!ID.matcher(v).matches()) throw new IllegalArgumentException("bad " + k);
        return v;
    }

    private static JSONObject fail(Http h) throws Exception {
        String err = null;
        try { err = new JSONObject(h.body).optString("error", null); } catch (Exception ignored) { }
        return new JSONObject().put("code", h.code).put("error", clip(err == null ? (h.code == -1 ? h.body : "HTTP " + h.code) : err, 200));
    }

    static JSONArray compactBots(JSONObject all) throws Exception {
        JSONArray bots = all.optJSONArray("bots"), out = new JSONArray();
        if (bots == null) return out;
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < bots.length(); i++) {
            JSONObject b = bots.optJSONObject(i);
            if (b == null || !ID.matcher(b.optString("id")).matches()) continue;
            List<JSONObject> ts = new ArrayList<>();
            JSONArray tasks = b.optJSONArray("tasks");
            for (int k = 0; tasks != null && k < tasks.length(); k++) {
                JSONObject t = tasks.optJSONObject(k);
                if (!personal(t)) continue;   // the person's own chats only
                if (!ID.matcher(t.optString("threadId")).matches()) continue;
                ts.add(t);
            }
            Collections.sort(ts, (x, y) -> Long.compare(y.optLong("updatedAt"), x.optLong("updatedAt")));
            JSONArray threads = new JSONArray();
            for (int k = 0; k < Math.min(5, ts.size()); k++) {
                JSONObject t = ts.get(k);
                threads.put(new JSONObject().put("id", t.optString("threadId")).put("title", clip(t.optString("title", ""), 48))
                        .put("at", t.optLong("updatedAt")).put("busy", t.optBoolean("busy")).put("unread", t.optBoolean("unread")));
            }
            String sec = b.optString("section", "");
            list.add(new JSONObject().put("id", b.optString("id")).put("name", clip(b.optString("name", "?"), 40))
                    .put("title", clip(b.optString("title", ""), 60)).put("section", "null".equals(sec) ? "" : clip(sec, 40))
                    .put("busy", b.optBoolean("busy")).put("unread", b.optBoolean("unread")).put("threads", threads));
        }
        // The configured start bot first; then the order OpenMausBot shows them in.
        for (JSONObject b : list) if (START_BOT.equals(b.optString("id"))) out.put(b);
        for (JSONObject b : list) if (!START_BOT.equals(b.optString("id"))) out.put(b);
        return out;
    }

    static JSONArray compactMessages(JSONObject page) throws Exception {
        JSONArray ms = page.optJSONArray("messages");
        List<JSONObject> keep = new ArrayList<>();
        for (int i = 0; ms != null && i < ms.length(); i++) {
            JSONObject m = ms.optJSONObject(i);
            if (m == null) continue;
            JSONObject card = card(m);
            if (card != null) { keep.add(card); continue; }
            if (!"text".equals(m.optString("kind"))) continue;
            String role = m.optString("role");
            if (!"user".equals(role) && !"bot".equals(role)) continue;
            String text = m.optString("text", "").trim();
            if (text.isEmpty()) continue;
            JSONObject o = new JSONObject().put("id", m.optString("id")).put("r", "user".equals(role) ? "me" : "bot")
                    .put("t", clip(text, 2500)).put("at", m.optLong("at"));
            if ("bot".equals(role)) o.put("req", m.optString("requestMessageId", "")).put("end", m.optBoolean("turnTerminal"));
            keep.add(o);
        }
        // newest last; drop the oldest until it fits in one watch message
        int total = 0, from = keep.size();
        while (from > 0 && total + keep.get(from - 1).toString().length() < OUT_MAX - 2048) { from--; total += keep.get(from).toString().length(); }
        JSONArray out = new JSONArray();
        for (int i = from; i < keep.size(); i++) out.put(keep.get(i));
        return out;
    }

    /**
     * Approval / question cards ("options") and widget cards, reduced to what a read-only watch card shows:
     * title, a short description, the choices, and whether it was answered. Request payloads, tool details and
     * secrets/sign-in cards are never passed on; answering stays in the OpenMausBot app.
     */
    static JSONObject card(JSONObject m) throws Exception {
        String kind = m.optString("kind");
        if (!"bot".equals(m.optString("role"))) return null;
        if ("options".equals(kind)) {
            JSONObject c = m.optJSONObject("card");
            if (c == null) return null;
            JSONArray opts = new JSONArray(), src = c.optJSONArray("options");
            for (int i = 0; src != null && i < src.length() && i < 6; i++) {
                Object o = src.opt(i);
                String label = o instanceof JSONObject ? ((JSONObject) o).optString("label", "") : String.valueOf(o);
                if (!label.isEmpty()) opts.put(clip(label, 40));
            }
            boolean done = c.has("answered") || c.optBoolean("dismissed") || c.optBoolean("autoApplied");
            String state = !done ? "waiting" : c.has("answered") ? clip(c.optString("answered"), 24) : "closed";
            return new JSONObject().put("id", m.optString("id")).put("k", "card").put("type", "approval")
                    .put("title", clip(c.optString("title", "Request"), 120)).put("sub", clip(c.optString("subtitle", ""), 400))
                    .put("opts", opts).put("state", state).put("at", m.optLong("at"));
        }
        if ("widget".equals(kind)) {
            String text = m.optString("text", "").replaceAll("\\*\\*", "").trim();
            if (text.isEmpty()) return null;
            int nl = text.indexOf('\n');
            return new JSONObject().put("id", m.optString("id")).put("k", "card").put("type", "widget")
                    .put("title", clip(nl > 0 ? text.substring(0, nl) : text, 120))
                    .put("sub", clip(nl > 0 ? text.substring(nl + 1) : "", 400)).put("state", "").put("at", m.optLong("at"));
        }
        return null;
    }

    static String clip(String s, int n) { return s == null ? "" : s.length() <= n ? s : s.substring(0, n - 1) + "…"; }

    static final class Http { int code; String body; }

    static Http http(String method, String path, String body, String token, int timeoutSec) {
        Http r = new Http();
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(Session.BASE + path).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeoutSec * 1000);
            c.setRequestMethod(method);
            if (token != null) c.setRequestProperty("Authorization", "Bearer " + token);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream os = c.getOutputStream()) { os.write(b); }
            }
            r.code = c.getResponseCode();
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            r.body = in == null ? "" : read(in);
        } catch (Exception e) {
            android.util.Log.w("MausHelper", "MausBot unreachable: " + e.getClass().getSimpleName());
            r.code = -1; r.body = e.getClass().getSimpleName();
        } finally { if (c != null) c.disconnect(); }
        return r;
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) { o.write(buf, 0, n); if (o.size() > READ_MAX) throw new IllegalStateException("too large"); }
        in.close();
        return o.toString("UTF-8");
    }
}
