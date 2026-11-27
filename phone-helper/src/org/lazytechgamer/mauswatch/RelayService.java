package org.lazytechgamer.mauswatch;

import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Passes MausBot Watch's Bot API calls on over this phone's network (and so its Tailscale), then sends the
 * answer back. It only ever talks to MausBot's own Bot API address, keeps nothing, and logs no key or text.
 * Google Play services delivers messages here only from the same app (same package and signing key).
 */
public class RelayService extends WearableListenerService {
    static final String ALLOWED = Config.BOT_API_URL + "/hooks/api/bots/";   // Bot API, set in config.properties
    static final String REQ = "/mausbot/req", RESP = "/mausbot/resp";
    private static final int MAX_BODY = 90 * 1024;   // Data Layer messages must stay under 100 KB

    @Override public void onMessageReceived(MessageEvent ev) {
        if (!REQ.equals(ev.getPath())) return;
        JSONObject out = new JSONObject();
        try {
            JSONObject req = new JSONObject(new String(ev.getData(), StandardCharsets.UTF_8));
            out.put("id", req.optString("id"));
            if (req.has("op")) {   // chat with any bot over this phone's paired session (see Ops for the full list)
                JSONObject r = Ops.run(this, req);
                java.util.Iterator<String> k = r.keys();
                while (k.hasNext()) { String n = k.next(); out.put(n, r.get(n)); }
            } else {
                forward(req, out);   // MausBot's Bot API, as in 1.3
            }
        } catch (IllegalArgumentException e) {
            try { out.put("code", 400).put("error", "request not allowed"); } catch (Exception ignored) { }
        } catch (Exception e) {
            try { out.put("code", -1).put("error", e.getClass().getSimpleName()); } catch (Exception ignored) { }
        }
        try {
            Tasks.await(Wearable.getMessageClient(this).sendMessage(ev.getSourceNodeId(), RESP,
                    out.toString().getBytes(StandardCharsets.UTF_8)), 20, TimeUnit.SECONDS);
        } catch (Exception e) {
            android.util.Log.w("MausHelper", "reply to watch failed: " + e.getClass().getSimpleName());
        }
    }

    private static void forward(JSONObject req, JSONObject out) throws Exception {
        String method = req.optString("method"), url = req.optString("url"), key = req.optString("key");
        int timeout = Math.max(10, Math.min(req.optInt("timeout", 60), 180));
        if (!("GET".equals(method) || "POST".equals(method)) || !url.startsWith(ALLOWED) || url.contains("..")
                || key.isEmpty()) {
            out.put("code", -1).put("error", "request not allowed");
            return;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(timeout * 1000);
            c.setRequestMethod(method);
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Accept", "application/json");
            if ("POST".equals(method)) {
                byte[] b = req.optString("body", "{}").getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(b.length);
                try (OutputStream os = c.getOutputStream()) { os.write(b); }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            out.put("code", code).put("body", in == null ? "" : read(in));
        } catch (Exception e) {
            android.util.Log.w("MausHelper", "MausBot unreachable: " + e.getClass().getSimpleName());
            out.put("code", -1).put("error", e.getClass().getSimpleName());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String read(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0 && o.size() < MAX_BODY) o.write(buf, 0, Math.min(n, MAX_BODY - o.size()));
        in.close();
        return o.toString("UTF-8");
    }
}
