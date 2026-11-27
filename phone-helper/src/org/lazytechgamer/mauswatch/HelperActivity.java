package org.lazytechgamer.mauswatch;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.Wearable;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** One screen: is the watch connected, and can this phone reach MausBot over Tailscale? Nothing to set up. */
public class HelperActivity extends Activity {
    private TextView watch, server, pairState;
    private EditText code;
    private Button pair, unpair, ask;
    private volatile boolean asking;
    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        float d = getResources().getDisplayMetrics().density;
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding((int) (24 * d), (int) (48 * d), (int) (24 * d), (int) (24 * d));
        col.setBackgroundColor(Color.BLACK);
        ImageView img = new ImageView(this);
        img.setImageResource(R.drawable.mascot);
        col.addView(img, new LinearLayout.LayoutParams((int) (120 * d), (int) (120 * d)));
        TextView title = text(22, Color.WHITE);
        title.setText("MausBot Helper");
        col.addView(title);
        TextView about = text(15, 0xFFB0B0B0);
        about.setText("Passes messages from MausBot on your watch to MausBot over this phone's Tailscale. "
                + "It runs on its own; you don't need to keep this screen open.");
        col.addView(about);
        watch = text(17, Color.WHITE);
        server = text(17, Color.WHITE);
        col.addView(watch);
        col.addView(server);
        Button again = new Button(this);
        again.setText("Check again");
        again.setOnClickListener(v -> check());
        col.addView(again);

        // Optional: chat with every bot from the watch. The helper asks MausBot for a "chat and approvals only" sign-in the
        // owner allows on the computer, or takes a Chat and approvals only pairing code typed here. Never share a code anywhere else.
        TextView allTitle = text(19, Color.WHITE);
        allTitle.setText("All bots on your watch");
        col.addView(allTitle);
        pairState = text(15, 0xFFB0B0B0);
        col.addView(pairState);
        ask = new Button(this);
        ask.setText("Ask my computer to allow this");
        ask.setOnClickListener(v -> doAsk());
        col.addView(ask);
        code = new EditText(this);
        code.setHint("Pairing code, like 7KQ2-M9XD-H4TP");
        code.setHintTextColor(0xFF777777);
        code.setTextColor(Color.WHITE);
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        col.addView(code, new LinearLayout.LayoutParams(-1, -2));
        pair = new Button(this);
        pair.setText("Pair");
        pair.setOnClickListener(v -> doPair());
        col.addView(pair);
        unpair = new Button(this);
        unpair.setText("Unpair");
        unpair.setOnClickListener(v -> doUnpair());
        col.addView(unpair);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.BLACK);
        sv.addView(col);
        setContentView(sv);
        showPair(null);
    }

    @Override protected void onResume() { super.onResume(); check(); }

    private void showPair(String problem) {
        Session ses = new Session(this);
        boolean on = ses.paired();
        String when = on ? android.text.format.DateFormat.getDateFormat(this).format(new java.util.Date(ses.pairedAt())) : "";
        pairState.setText(problem != null ? problem : on
                ? "✓ Paired on " + when + ". Your watch can see and message all your bots. Revoke anytime in OpenMausBot → Settings → Devices."
                : "Not paired: the watch talks to MausBot only. To use all bots, tap \"Ask my computer to allow this\" and click "
                + "Allow when MausBot on your computer asks. It gets chat and approvals only, never full access. "
                + "(Or type a \"Chat and approvals only\" pairing code below. Never send a code in a chat.)");
        code.setVisibility(on ? android.view.View.GONE : android.view.View.VISIBLE);
        pair.setVisibility(on ? android.view.View.GONE : android.view.View.VISIBLE);
        unpair.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
        ask.setVisibility(on ? android.view.View.GONE : android.view.View.VISIBLE);
        ask.setEnabled(!asking);
    }

    /** Sign in as "chat and approvals only" by asking MausBot on the computer, which shows a prompt the owner allows or denies.
     *  Uses MausBot's own terminal sign-in flow: only this phone holds the secret that collects the session. */
    private void doAsk() {
        if (asking) return;
        asking = true;
        ask.setEnabled(false);
        // Android freezes a backgrounded app within seconds, and MausBot drops an allowed sign-in the phone doesn't
        // collect within 2 minutes. Keep this screen on and in front while waiting so the phone collects it at once.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        pairState.setText("Asking your computer…");
        new Thread(() -> {
            String msg = null;
            try {
                byte[] secret = new byte[32];
                new java.security.SecureRandom().nextBytes(secret);
                int f = android.util.Base64.URL_SAFE | android.util.Base64.NO_PADDING | android.util.Base64.NO_WRAP;
                String verifier = android.util.Base64.encodeToString(secret, f);
                String hash = android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                        .digest(verifier.getBytes("US-ASCII")), f);
                String start = new JSONObject().put("label", Config.DEVICE_LABEL).put("scope", "client")
                        .put("verifierHash", hash).toString();
                Ops.Http h = Ops.http("POST", "/api/auth/cli-login", start, null, 20);
                if (h.code == -1) throw new java.io.IOException("offline");
                if (h.code != 201) {
                    String e = null;
                    try { e = new JSONObject(h.body).optString("error", null); } catch (Exception ignored) { }
                    msg = "Your computer refused the request" + (e == null ? " (" + h.code + ")" : ": " + e) + ".";
                } else {
                    JSONObject j = new JSONObject(h.body);
                    String id = j.getString("id"), match = j.optString("code", "");
                    long until = j.optLong("expiresAt", System.currentTimeMillis() + 600000);
                    ui.post(() -> pairState.setText("On your computer, MausBot asks to allow \"" + Config.DEVICE_LABEL + "\" "
                            + "for chat and approvals only. Check it shows " + match + ", then click Allow. Keep this screen open until it says Paired."));
                    String poll = new JSONObject().put("verifier", verifier).toString();
                    while (msg == null && System.currentTimeMillis() < until + 5000) {
                        Thread.sleep(2000);
                        Ops.Http p = Ops.http("POST", "/api/auth/cli-login/" + id, poll, null, 20);
                        if (p.code == 202 || p.code == -1) continue;
                        if (p.code == 200) {
                            JSONObject r = new JSONObject(p.body);
                            String token = r.optString("token", "");
                            JSONObject session = r.optJSONObject("session");
                            org.json.JSONArray scopes = session == null ? null : session.optJSONArray("scopes");
                            if (token.isEmpty()) msg = "MausBot didn't return a session. Try again.";
                            else if (scopes == null || scopes.length() != 1 || !"client".equals(scopes.optString(0))) {
                                Ops.http("POST", "/api/auth/logout", "{}", token, 15);   // never keep more than chat and approvals
                                msg = "MausBot offered more than chat and approvals, so the helper signed it out. Try again.";
                            } else { new Session(this).save(token, session.optString("label", "")); msg = ""; }
                        } else if (p.code == 403) msg = "It was denied on your computer. Tap the button to ask again.";
                        else msg = "The request ended before the phone collected it (" + p.code + "). Keep this screen open and tap the button to ask again.";
                    }
                    if (msg == null) msg = "No answer within 10 minutes. Tap the button to ask again.";
                }
            } catch (java.io.IOException e) { msg = "Can't reach MausBot. Turn Tailscale on, then try again.";
            } catch (Exception e) { msg = "Couldn't finish signing in on this phone. Try again."; }
            final String fm = msg.isEmpty() ? null : msg;
            ui.post(() -> { asking = false; getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); showPair(fm); });
        }).start();
    }

    private void doPair() {
        String raw = code.getText().toString().trim();
        // A copied pairing link carries the code as ?code=, ?token= or #code=; take it from there.
        java.util.regex.Matcher lm = java.util.regex.Pattern.compile("[?#&](?:code|token)=([A-Za-z0-9-]+)").matcher(raw);
        if (lm.find()) raw = lm.group(1);
        final String c = raw.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        if (c.length() < 8) { showPair("Type the whole pairing code."); return; }
        pair.setEnabled(false);
        pairState.setText("Pairing…");
        new Thread(() -> {
            String msg = null;
            try {
                String body = new JSONObject().put("code", c).put("label", Config.DEVICE_LABEL).toString();
                Ops.Http h = Ops.http("POST", "/api/auth/pair", body, null, 20);
                if (h.code == 200) {
                    JSONObject j = new JSONObject(h.body);
                    String token = j.optString("token", "");
                    JSONObject session = j.optJSONObject("session");
                    String label = session == null ? "" : session.optString("label", "");
                    if (token.isEmpty()) msg = "MausBot didn't return a session. Try a new code.";
                    else {
                        org.json.JSONArray scopes = session == null ? null : session.optJSONArray("scopes");
                        if (scopes == null || scopes.length() != 1 || !"client".equals(scopes.optString(0)))
                            msg = "Create a Chat and approvals only code in Devices.";
                        else new Session(this).save(token, label);
                    }
                } else if (h.code == -1) {
                    msg = "Can't reach MausBot. Turn Tailscale on, then try again.";
                } else {
                    String e = null;
                    try { e = new JSONObject(h.body).optString("error", null); } catch (Exception ignored) { }
                    msg = "Pairing refused" + (e == null ? " (" + h.code + ")" : ": " + e) + ". Create a new code and try again.";
                }
            } catch (Exception e) { msg = "Couldn't save the pairing securely on this phone."; }
            final String fm = msg;
            ui.post(() -> { code.setText(""); pair.setEnabled(true); showPair(fm); });
        }).start();
    }

    private void doUnpair() {
        Session ses = new Session(this);
        String token = ses.token();
        unpair.setEnabled(false);
        new Thread(() -> {
            if (token != null) Ops.http("POST", "/api/auth/logout", "{}", token, 15);   // ends the session on the server too
            ses.forget();
            ui.post(() -> { unpair.setEnabled(true); showPair("Unpaired. The watch is back to MausBot only."); });
        }).start();
    }

    private TextView text(int sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, (int) (16 * getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    private void check() {
        watch.setText("Watch: checking…");
        server.setText("MausBot: checking…");
        new Thread(() -> {
            String w;
            try {
                List<Node> nodes = Tasks.await(Wearable.getNodeClient(this).getConnectedNodes(), 10, TimeUnit.SECONDS);
                w = nodes.isEmpty() ? "Watch: ✗ not connected" : "Watch: ✓ " + nodes.get(0).getDisplayName();
            } catch (Exception e) { w = "Watch: ✗ not found. Check the watch's companion app is connected."; }
            String s;
            HttpURLConnection c = null;
            try {
                // No key is sent: MausBot answering at all (it says "unauthorized") proves the Tailscale path works.
                c = (HttpURLConnection) new URL(RelayService.ALLOWED + "x/messages?thread=x").openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                int code = c.getResponseCode();
                s = code > 0 ? "MausBot: ✓ reachable over Tailscale" : "MausBot: ✗ no answer";
            } catch (Exception e) {
                s = "MausBot: ✗ can't reach it. Turn Tailscale on.";
            } finally { if (c != null) c.disconnect(); }
            final String fw = w, fs = s;
            ui.post(() -> { watch.setText(fw); server.setText(fs); });
        }).start();
    }
}
