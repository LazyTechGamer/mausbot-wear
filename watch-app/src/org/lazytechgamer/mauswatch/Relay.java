package org.lazytechgamer.mauswatch;

import android.content.Context;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.CapabilityClient;
import com.google.android.gms.wearable.CapabilityInfo;
import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Sends a Bot API call through the MausBot Watch Helper on the paired phone, so it travels over the phone's
 * Tailscale. Watch traffic routed through the phone's Bluetooth proxy skips the phone's VPN, so a direct call
 * can't reach a Tailscale-only address. The Data Layer only connects apps with this package name and signing key.
 */
final class Relay {
    static final String CAPABILITY = "mausbot_relay";
    static final String REQ = "/mausbot/req", RESP = "/mausbot/resp";

    /** @return the result, or null when no phone helper is reachable (caller then tries directly). */
    static Api.Result call(Context ctx, String method, String url, String body, String key, int timeoutSec) {
        Api.Result r = new Api.Result();
        try {
            JSONObject req = new JSONObject().put("method",method).put("url",url).put("key",key).put("timeout",timeoutSec);
            if (body != null) req.put("body", body);
            JSONObject j = exchange(ctx, req, timeoutSec);
            if (j == null) return null;
            r.code = j.optInt("code", -1);
            if (r.code == -1) { r.error = "phone: " + j.optString("error", "network"); return r; }
            Api.parse(r, j.optString("body", ""));
            return r;
        } catch (Exception e) {
            r.code = -1; r.error = "Check conversation before retrying"; return r;
        }
    }
    static JSONObject exchange(Context ctx, JSONObject req, int timeoutSec) throws Exception {
        Node node;
        try {
            CapabilityInfo info = Tasks.await(Wearable.getCapabilityClient(ctx)
                    .getCapability(CAPABILITY, CapabilityClient.FILTER_REACHABLE), 5, TimeUnit.SECONDS);
            node = null;
            for (Node n : info.getNodes()) { if (node == null || n.isNearby()) node = n; }
        } catch (Exception e) {
            android.util.Log.w("MausWatch", "relay lookup: " + e.getClass().getSimpleName());
            return null;
        }
        if (node == null) return null;

        final String id = UUID.randomUUID().toString();
        final CountDownLatch done = new CountDownLatch(1);
        final JSONObject[] got = new JSONObject[1];
        final String phone = node.getId();
        MessageClient mc = Wearable.getMessageClient(ctx);
        MessageClient.OnMessageReceivedListener l = (MessageEvent ev) -> {
            if (!RESP.equals(ev.getPath()) || !phone.equals(ev.getSourceNodeId())) return;
            try {
                JSONObject j = new JSONObject(new String(ev.getData(), StandardCharsets.UTF_8));
                if (id.equals(j.optString("id"))) { got[0] = j; done.countDown(); }
            } catch (Exception ignored) { }
        };
        try {
            Tasks.await(mc.addListener(l), 5, TimeUnit.SECONDS);
            req.put("id", id);
            Tasks.await(mc.sendMessage(phone, REQ, req.toString().getBytes(StandardCharsets.UTF_8)), 15, TimeUnit.SECONDS);
            if (!done.await(timeoutSec+25,TimeUnit.SECONDS)) throw new java.io.IOException("No confirmation");
            return got[0];
        } finally { mc.removeListener(l); }
    }
}
