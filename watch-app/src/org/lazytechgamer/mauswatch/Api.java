package org.lazytechgamer.mauswatch;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** OpenMausBot Bot API: POST /hooks/api/bots/<id>/messages, GET ...?thread=<id>. HTTPS + bearer key only. */
final class Api {
    static final class Result {
        int code;            // HTTP status, or -1 for a network failure
        String reply, thread, status, error;
        boolean hasReply() { return code == 200 && reply != null; }
    }

    private final String base, bot, key;
    private final android.content.Context ctx;
    Api(android.content.Context ctx, String base, String bot, String key) {
        this.ctx = ctx == null ? null : ctx.getApplicationContext(); this.base = base; this.bot = bot; this.key = key;
    }

    private String endpoint() { return base + "/hooks/api/bots/" + bot + "/messages"; }

    Result send(String message, String thread, int waitSeconds) {
        try {
            JSONObject body = new JSONObject();
            body.put("message", message);
            if (thread != null) body.put("thread", thread);
            body.put("wait", waitSeconds);
            return call("POST", endpoint(), body.toString(), waitSeconds + 20);
        } catch (Exception e) { return failure(e); }
    }

    Result poll(String thread) {
        try {
            return call("GET", endpoint() + "?thread=" + URLEncoder.encode(thread, "UTF-8"), null, 30);
        } catch (Exception e) { return failure(e); }
    }

    private Result call(String method, String url, String body, int readTimeoutSec) {
        if (ctx != null) {   // Through the phone helper first: it is the path that reaches Tailscale.
            Result viaPhone = Relay.call(ctx, method, url, body, key, readTimeoutSec);
            if (viaPhone != null) return viaPhone;
        }
        HttpURLConnection c = null;
        Result r = new Result();
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(readTimeoutSec * 1000);
            c.setRequestMethod(method);
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Accept", "application/json");
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream os = c.getOutputStream()) { os.write(b); }
            }
            r.code = c.getResponseCode();
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            parse(r, in == null ? "" : read(in));
            return r;
        } catch (Exception e) {
            return failure(e);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** Fills r from a Bot API response body; r.code must already be set. */
    static void parse(Result r, String text) {
        JSONObject j = null;
        try { j = new JSONObject(text); } catch (Exception ignored) { }
        if (j != null) {
            r.reply = j.has("reply") ? j.optString("reply") : null;
            r.thread = j.optString("thread", null);
            r.status = j.optString("status", null);
            r.error = j.optString("error", null);
        }
        if (r.code >= 400 && r.error == null) r.error = "HTTP " + r.code;
    }

    private static Result failure(Exception e) {
        // Network failures only: the exception names the host, never the key (it travels in a header, not the URL).
        android.util.Log.w("MausWatch", "network: " + e.getClass().getSimpleName() + ": " + e.getMessage()
                + (e.getCause() == null ? "" : " / " + e.getCause().getClass().getSimpleName() + ": " + e.getCause().getMessage()));
        Result r = new Result();
        r.code = -1;
        r.error = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return r;
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) { out.write(buf, 0, n); if (out.size() > 512 * 1024) break; }
        in.close();
        return out.toString("UTF-8");
    }
}
