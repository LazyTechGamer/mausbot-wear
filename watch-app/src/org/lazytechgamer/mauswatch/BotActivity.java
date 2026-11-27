package org.lazytechgamer.mauswatch;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.speech.RecognizerIntent;
import android.speech.tts.TextToSpeech;
import android.text.InputType;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * All bots on the wrist, through the paired phone helper. Opens on the configured start bot (or the bot list) every cold start.
 * The selected bot's conversation is shown as Chat (bubbles) or Cards (question + answer cards, plus read-only
 * approval / widget cards); both views read the same per-bot thread. Each bot keeps its own thread, draft and
 * send id, and any reply that arrives after a switch is dropped (epoch guard). A resend after an unclear result
 * reuses the same send id, so OpenMausBot posts it once.
 */
public class BotActivity extends Activity implements TextToSpeech.OnInitListener {
    static final String START_BOT = Config.START_BOT_ID;   // may be empty: then the bot list opens first
    private static final int BLACK = 0xFF000000, IN_BUBBLE = 0xFF1F1F1F, OUT_BUBBLE = 0xFF0B6BDE, BTN = 0xFF2A2A2A,
            CARD = 0xFF1C1C1E, EDGE = 0xFF3A3A3C, MUTED = 0xFFA8ADB3, WARN = 0xFFFFC166, ERR = 0xFFFFB4A9, OK = 0xFF8AD69B;
    private static final long POLL_MS = 3000, GIVE_UP_MS = 6 * 60 * 1000;

    private enum Screen { CONVO, BOTS, THREADS, TYPE }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private SharedPreferences st;
    private FrameLayout root;
    private int W;
    private Screen screen = Screen.CONVO;
    private String bot = START_BOT, name = Config.START_BOT_NAME;
    private JSONArray roster;            // compact bots from the helper
    private String notice; private int noticeColor = ERR; private Runnable noticeAction; private String noticeActionLabel;
    private boolean sending, waiting, loading, rosterLoading;
    private int epoch;                   // bumps on every bot / thread switch; late results from an older epoch are dropped
    private boolean reviewing;
    private TextToSpeech tts; private boolean ttsReady; private String speakLater;

    interface Reply { void show(JSONObject data) throws Exception; }

    // ---------- lifecycle ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = getSharedPreferences("multiBot", MODE_PRIVATE);
        W = getResources().getDisplayMetrics().widthPixels;
        root = new FrameLayout(this);
        root.setBackgroundColor(BLACK);
        setContentView(root);
        String cached = st.getString("roster", null);
        try { if (cached != null) roster = new JSONArray(cached); } catch (Exception ignored) { }
        if (START_BOT.isEmpty()) { screen = Screen.BOTS; render(); loadRoster(true); return; }   // no start bot: pick one
        open(START_BOT, Config.START_BOT_NAME);   // default recipient on every cold start
        loadRoster(false);
    }

    @Override protected void onDestroy() { epoch++; if (tts != null) tts.shutdown(); super.onDestroy(); }

    @Override public void onBackPressed() {
        if (sending) return;
        if (bot.isEmpty()) { super.onBackPressed(); return; }   // nothing picked yet
        if (screen == Screen.TYPE || screen == Screen.BOTS || screen == Screen.THREADS) { go(Screen.CONVO); return; }
        if (reviewing) { reviewing = false; render(); return; }
        super.onBackPressed();
    }

    private void go(Screen s) { screen = s; render(); }

    // ---------- per-bot state ----------

    private String get(String f) { return st.getString(bot + "|" + f, ""); }
    private void put(String f, String v) { st.edit().putString(bot + "|" + f, v).commit(); }
    private String thread() { return get("thread"); }
    private boolean cards() { return st.getBoolean("cards", false); }
    private boolean fixture() { return st.getBoolean("fixture", false); }

    private JSONArray cachedMessages() {
        String t = thread();
        if (t.isEmpty()) return new JSONArray();
        try { return new JSONArray(st.getString(bot + "|msgs|" + t, "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private void open(String id, String label) {
        epoch++;
        bot = id; name = label;
        notice = null; noticeAction = null; reviewing = !get("draft").isEmpty() && !get("pending").isEmpty();
        sending = false; waiting = false; loading = false;
        screen = Screen.CONVO;
        render();
        if (!thread().isEmpty()) { load(false); watch(epoch, System.currentTimeMillis(), true); }
    }

    private void openThread(String t) {
        epoch++;
        put("thread", t);
        notice = null; waiting = false; sending = false;
        screen = Screen.CONVO;
        render();
        load(false);
        watch(epoch, System.currentTimeMillis(), true);
    }

    // ---------- helper calls ----------

    private JSONObject req(String op) throws Exception { return new JSONObject().put("op", op).put("bot", bot); }

    /** Runs one helper request. cb runs only if the bot/thread is still the one the request was made for. */
    private void call(JSONObject req, int timeoutSec, Reply cb, Runnable onFail) {
        final int my = epoch;
        final String forBot = bot;
        final boolean demo = fixture();
        new Thread(() -> {
            JSONObject result = null;
            try { result = demo ? Fixture.exchange(this, req) : Relay.exchange(this, req, timeoutSec); } catch (Exception ignored) { }
            final JSONObject data = result;
            ui.post(() -> {
                if (isDestroyed() || my != epoch || !forBot.equals(bot)) return;   // stale: user switched bot or thread
                int code = data == null ? 0 : data.optInt("code");
                if (data == null || code < 200 || code >= 300) {
                    explain(data);
                    if (onFail != null) onFail.run();
                    render();
                    return;
                }
                try { cb.show(data); } catch (Exception e) { setNotice("Unexpected answer from the phone helper.", ERR, null, null); render(); }
            });
        }).start();
    }

    private void explain(JSONObject data) {
        if (data == null) {
            setNotice("Your phone helper didn't answer. Keep the phone nearby with MausBot Helper installed and Tailscale on.",
                    ERR, "Try again", this::retryLast);
            return;
        }
        int code = data.optInt("code");
        String err = data.optString("error", "");
        if (code == -2) setNotice("Pair MausBot Helper on your phone to reach all your bots. MausBot classic still works.",
                WARN, "MausBot classic", () -> startActivity(new Intent(this, MainActivity.class)));
        else if (code == 401) setNotice("The phone's pairing has expired or was revoked. Pair MausBot Helper again on your phone.", WARN, null, null);
        else if (code == 403) setNotice(name + " isn't available to you here (" + (err.isEmpty() ? "access denied" : err) + ").", ERR, "All bots", () -> go(Screen.BOTS));
        else if (code == 404) { put("thread", ""); setNotice("That conversation is gone. Your next message starts a new one.", WARN, null, null); }
        else if (code == -1) setNotice("Your phone can't reach OpenMausBot. Check that Tailscale is on.", ERR, "Try again", this::retryLast);
        else if (code == 429) setNotice("Too many requests. Wait a moment.", WARN, "Try again", this::retryLast);
        else setNotice("Something went wrong (" + (err.isEmpty() ? "HTTP " + code : err) + ").", ERR, "Try again", this::retryLast);
    }

    private Runnable last;
    private void retryLast() { notice = null; if (last != null) last.run(); else render(); }

    private void loadRoster(boolean show) {
        if (rosterLoading) return;
        rosterLoading = true;
        last = () -> loadRoster(true);
        if (show) render();
        final int my = epoch;
        final boolean demo = fixture();
        new Thread(() -> {
            JSONObject r = null;
            try { r = demo ? Fixture.exchange(this, new JSONObject().put("op", "bots")) : Relay.exchange(this, new JSONObject().put("op", "bots"), 30); }
            catch (Exception ignored) { }
            final JSONObject data = r;
            ui.post(() -> {
                rosterLoading = false;
                if (isDestroyed()) return;
                if (data != null && data.optInt("code") == 200 && data.optJSONArray("bots") != null) {
                    roster = data.optJSONArray("bots");
                    st.edit().putString("roster", roster.toString()).apply();
                    JSONObject me = find(bot);
                    if (me != null) name = me.optString("name", name);
                } else if (show || screen == Screen.BOTS) {
                    if (my == epoch) explain(data);
                }
                if (screen == Screen.BOTS || show) render();
            });
        }).start();
    }

    private JSONObject find(String id) {
        for (int i = 0; roster != null && i < roster.length(); i++) {
            JSONObject b = roster.optJSONObject(i);
            if (b != null && id.equals(b.optString("id"))) return b;
        }
        return null;
    }

    private void load(boolean quiet) {
        String t = thread();
        if (t.isEmpty()) { render(); return; }
        last = () -> load(false);
        loading = !quiet; if (!quiet) render();
        try {
            call(req("messages").put("thread", t), 30, data -> {
                loading = false;
                if (!t.equals(data.optString("thread", t))) return;  // answer for another thread
                st.edit().putString(bot + "|msgs|" + t, data.optJSONArray("messages").toString()).commit();
                render();
            }, () -> loading = false);
        } catch (Exception e) { loading = false; render(); }
    }

    // ---------- send ----------

    private void send() {
        String draft = get("draft").trim();
        if (draft.isEmpty() || sending) return;
        sending = true; reviewing = false; notice = null;
        last = this::send;
        // Same thread + same words = same send id, so a resend after an unclear result posts once.
        String fp = thread() + "\n" + draft;
        if (!fp.equals(get("pending")) || get("sendId").isEmpty())
            st.edit().putString(bot + "|pending", fp).putString(bot + "|sendId", UUID.randomUUID().toString().replace("-", "")).commit();
        render();
        try {
            if (thread().isEmpty()) {
                call(req("newThread"), 30, data -> {
                    String t = data.optString("thread");
                    if (t.isEmpty()) throw new IllegalStateException();
                    put("thread", t);
                    st.edit().putString(bot + "|pending", t + "\n" + draft).commit();
                    post(draft);
                }, () -> { sending = false; reviewing = true; });
                return;
            }
            post(draft);
        } catch (Exception e) { sending = false; reviewing = true; render(); }
    }

    private void post(String draft) throws Exception {
        final String t = thread();
        call(req("send").put("thread", t).put("sendId", get("sendId")).put("text", draft), 40, data -> {
            sending = false;
            // accepted: show it right away, then wait for the reply
            JSONArray m = cachedMessages();
            m.put(new JSONObject().put("r", "me").put("t", draft).put("at", System.currentTimeMillis()).put("id", data.optString("msgId", "local")));
            st.edit().putString(bot + "|msgs|" + t, m.toString()).putString(bot + "|draft", "")
                    .putString(bot + "|pending", "").putString(bot + "|sendId", "").commit();
            waiting = true;
            render();
            watch(epoch, System.currentTimeMillis(), true);
        }, () -> { sending = false; reviewing = true; });
    }

    /** Polls "is the bot still answering" for this bot/thread, then reloads the conversation. */
    private void watch(int my, long since, boolean first) {
        final String t = thread();
        ui.postDelayed(() -> {
            if (my != epoch || isDestroyed()) return;
            try {
                call(req("job").put("thread", t), 20, data -> {
                    if (data.optBoolean("busy") && System.currentTimeMillis() - since < GIVE_UP_MS) {
                        if (!waiting) { waiting = true; render(); }
                        watch(my, since, false); return;
                    }
                    boolean gaveUp = data.optBoolean("busy"), was = waiting;
                    waiting = false;
                    if (!was && !gaveUp) { render(); return; }   // nothing was pending: no reload, no buzz
                    if (gaveUp) setNotice(name + " is still working on it. Refresh later.", WARN, "Refresh", () -> load(false));
                    else buzz();
                    load(true);
                }, () -> waiting = false);
            } catch (Exception e) { waiting = false; render(); }
        }, first ? 1500 : POLL_MS);
    }

    // ---------- rendering ----------

    private void render() {
        root.removeAllViews();
        switch (screen) {
            case CONVO: renderConvo(); break;
            case BOTS: renderBots(); break;
            case THREADS: renderThreads(); break;
            case TYPE: renderType(); break;
        }
        noFocusBox(root);
        if (waiting || sending) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private static void noFocusBox(View v) {
        v.setDefaultFocusHighlightEnabled(false);
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) noFocusBox(((ViewGroup) v).getChildAt(i));
    }

    private LinearLayout scrollList(int bottomPad) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFocusable(true); sv.setFocusableInTouchMode(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setGravity(Gravity.CENTER_HORIZONTAL);
        int side = (int) (W * 0.11);
        list.setPadding(side, (int) (W * 0.13), side, bottomPad);
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        sv.setTag(list);
        return list;
    }

    private void renderConvo() {
        boolean cards = cards();
        LinearLayout list = scrollList((int) (W * 0.44));
        ScrollView sv = (ScrollView) list.getParent();

        // header: who you're talking to (tap to switch), then Chat | Cards for that same conversation
        TextView who = pill(name + "  ▾", v -> go(Screen.BOTS));
        who.setContentDescription("Talking to " + name + ". Tap to choose another bot.");
        list.addView(who, row(0));
        list.addView(viewToggle(cards), row(dp(6)));
        if (fixture()) list.addView(label("Demo data, not your account", 11, WARN, true), row(dp(4)));

        JSONArray h = cachedMessages();
        if (thread().isEmpty() && h.length() == 0 && !sending)
            list.addView(label("New chat with " + name, 14, MUTED, false), row(dp(14)));
        if (loading) list.addView(label("Loading…", 13, MUTED, false), row(dp(10)));

        String lastMe = null;
        for (int i = 0; i < h.length(); i++) {
            JSONObject o = h.optJSONObject(i);
            if (o == null) continue;
            String r = o.optString("r"), t = o.optString("t");
            if ("card".equals(o.optString("k"))) { list.addView(infoCard(o, cards), full(dp(cards ? 10 : 8))); continue; }
            if (cards) {
                if ("me".equals(r)) { if (lastMe != null) list.addView(caption("You: " + lastMe), right(dp(8))); lastMe = t; continue; }
                list.addView(answerCard(lastMe, MainActivity.tidy(t), o.optLong("at")), full(dp(10)));
                lastMe = null;
            } else {
                list.addView("me".equals(r) ? out(t, false) : in(MainActivity.tidy(t)), "me".equals(r) ? right(dp(8)) : left(dp(8)));
            }
        }
        if (cards && lastMe != null) list.addView(caption("You: " + lastMe), right(dp(8)));
        if (sending) list.addView(label("Sending to " + name + "…", 13, MUTED, false), row(dp(10)));
        if (waiting) { list.addView(typing(), left(dp(8))); }
        if (notice != null) list.addView(noticeView(), full(dp(10)));
        String draft = get("draft");
        if (reviewing && !draft.isEmpty()) {
            list.addView(label("Send to " + name + "?", 13, Color.WHITE, true), right(dp(12)));
            list.addView(out(draft, true), right(dp(4)));
        }
        final View lastMsg = list.getChildAt(list.getChildCount() - 1);
        if (!reviewing && !sending) list.addView(footer(), row((int) (W * 0.30)));

        // bottom bar: keyboard | bot | mic, or while reviewing: ✕ | bot | send
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{BLACK, BLACK, 0x00000000}));
        root.addView(fade, at(-1, (int) (W * 0.34), Gravity.BOTTOM, 0, 0));
        int s = (int) (W * 0.17), y = (int) (W * 0.09);
        boolean busy = sending || waiting;
        View l = reviewing ? circle(R.drawable.ic_close, BTN, "Cancel", v -> { reviewing = false; put("draft", ""); render(); })
                : circle(R.drawable.ic_keyboard, BTN, "Type to " + name, v -> go(Screen.TYPE));
        View r = reviewing ? circle(R.drawable.ic_send, OUT_BUBBLE, "Send to " + name, v -> send())
                : circle(R.drawable.ic_mic, BTN, "Talk to " + name, v -> dictate());
        l.setEnabled(!busy); r.setEnabled(!busy);   // one message at a time per bot; switching bots stays open l.setAlpha(busy ? .35f : 1f); r.setAlpha(busy ? .35f : 1f);
        root.addView(l, at(s, s, Gravity.BOTTOM | Gravity.LEFT, (int) (W * 0.20), y));
        root.addView(r, at(s, s, Gravity.BOTTOM | Gravity.RIGHT, (int) (W * 0.20), y));
        TextView badge = initials(name);
        badge.setOnClickListener(v -> { if (!sending) go(Screen.BOTS); });
        root.addView(badge, at((int) (W * 0.19), (int) (W * 0.19), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, (int) (W * 0.02)));
        if (busy) { ObjectAnimator a = ObjectAnimator.ofFloat(badge, "alpha", 1f, .35f); a.setDuration(700); a.setRepeatMode(ValueAnimator.REVERSE); a.setRepeatCount(ValueAnimator.INFINITE); a.start(); }

        final boolean empty = h.length() == 0 && notice == null && !reviewing;
        sv.post(() -> { if (empty) sv.scrollTo(0, 0); else sv.scrollTo(0, Math.max(0, lastMsg.getBottom() - (sv.getHeight() - (int) (W * 0.33)))); sv.requestFocus(); });
    }

    private View footer() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setGravity(Gravity.CENTER_HORIZONTAL);
        if (!thread().isEmpty()) f.addView(chip("Refresh replies", v -> load(false)), row(0));
        f.addView(viewToggle(cards()), row(dp(8)));
        f.addView(chip(name + " conversations", v -> go(Screen.THREADS)), row(dp(6)));
        f.addView(chip("New conversation", v -> { epoch++; put("thread", ""); put("draft", ""); notice = null; waiting = false; render(); }), row(dp(6)));
        f.addView(chip("All bots", v -> go(Screen.BOTS)), row(dp(6)));
        f.addView(chip("MausBot classic", v -> startActivity(new Intent(this, MainActivity.class))), row(dp(6)));
        f.addView(label("v" + version(), 11, MUTED, false), row(dp(8)));
        return f;
    }

    private void renderBots() {
        LinearLayout list = scrollList((int) (W * 0.30));
        list.addView(label("All bots", 17, Color.WHITE, true), row(0));
        if (fixture()) list.addView(label("Demo data, not your account", 11, WARN, true), row(dp(4)));
        if (rosterLoading) list.addView(label("Loading from your phone…", 13, MUTED, false), row(dp(8)));
        if (roster == null && !rosterLoading) {
            if (notice != null) list.addView(noticeView(), full(dp(10)));
            else list.addView(label("Bot list not loaded yet.", 13, MUTED, false), row(dp(8)));
        }
        for (int i = 0; roster != null && i < roster.length(); i++) {
            JSONObject b = roster.optJSONObject(i);
            if (b == null) continue;
            String id = b.optString("id"), nm = b.optString("name", "?"), sec = b.optString("section", "");
            String sub = (b.optBoolean("busy") ? "Working · " : "") + (b.optBoolean("unread") ? "New reply · " : "")
                    + (START_BOT.equals(id) ? "Default" : sec.isEmpty() ? b.optString("title", "") : sec);
            list.addView(botRow(nm, sub, id.equals(bot), v -> open(id, nm)), full(dp(8)));
        }
        list.addView(chip("Reload list", v -> loadRoster(true)), row(dp(12)));
        if (!bot.isEmpty()) list.addView(chip("Back to " + name, v -> go(Screen.CONVO)), row(dp(6)));
    }

    private void renderThreads() {
        LinearLayout list = scrollList((int) (W * 0.30));
        list.addView(label(name, 17, Color.WHITE, true), row(0));
        list.addView(label("Recent conversations", 12, MUTED, false), row(dp(2)));
        JSONObject b = find(bot);
        JSONArray ts = b == null ? null : b.optJSONArray("threads");
        if (ts == null || ts.length() == 0) list.addView(label("None to show yet.", 13, MUTED, false), row(dp(10)));
        for (int i = 0; ts != null && i < ts.length(); i++) {
            JSONObject t = ts.optJSONObject(i);
            if (t == null) continue;
            String id = t.optString("id"), title = t.optString("title", "");
            String when = t.optLong("at") > 0 ? DateFormat.getTimeFormat(this).format(new Date(t.optLong("at"))) : "";
            list.addView(botRow(title.isEmpty() ? "Conversation" : title, (t.optBoolean("busy") ? "Working · " : "") + when,
                    id.equals(thread()), v -> openThread(id)), full(dp(8)));
        }
        list.addView(chip("New conversation", v -> { epoch++; put("thread", ""); notice = null; go(Screen.CONVO); }), row(dp(12)));
        list.addView(chip("Back", v -> go(Screen.CONVO)), row(dp(6)));
    }

    private void renderType() {
        LinearLayout box = scrollList(W / 4);
        box.addView(label("Message for " + name, 14, MUTED, true), row(0));
        EditText e = new EditText(this);
        e.setText(get("draft"));
        e.setTextColor(Color.WHITE);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setMaxLines(5);
        e.setBackground(round(IN_BUBBLE, 8));
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        e.setMinWidth((int) (W * 0.7));
        e.setOnEditorActionListener((v, id, ev) -> { useTyped(e); return true; });
        box.addView(e, row(dp(8)));
        box.addView(chip("Done", v -> useTyped(e)), row(dp(10)));
        box.addView(chip("Cancel", v -> go(Screen.CONVO)), row(dp(6)));
        e.requestFocus();
        e.postDelayed(() -> { InputMethodManager im = getSystemService(InputMethodManager.class); if (im != null) im.showSoftInput(e, 0); }, 250);
    }

    private void useTyped(EditText e) {
        String t = e.getText().toString().trim();
        put("draft", t);
        reviewing = !t.isEmpty();
        go(Screen.CONVO);
    }

    // ---------- voice ----------

    private void dictate() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PROMPT, "To " + name);
        try { startActivityForResult(i, 1); }
        catch (Exception e) { toast("Voice input isn't available, so type instead."); go(Screen.TYPE); }
    }

    @Override protected void onActivityResult(int code, int result, Intent intent) {
        super.onActivityResult(code, result, intent);
        if (code != 1 || result != RESULT_OK || intent == null) return;
        List<String> words = intent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
        if (words != null && !words.isEmpty() && !words.get(0).trim().isEmpty()) {
            put("draft", words.get(0).trim()); reviewing = true; screen = Screen.CONVO; render();
        }
    }

    @Override public void onInit(int s) { ttsReady = s == TextToSpeech.SUCCESS; if (ttsReady && speakLater != null) speak(speakLater); speakLater = null; }
    private void speak(String text) {
        if (tts == null) { speakLater = text; tts = new TextToSpeech(this, this); return; }
        if (!ttsReady) { speakLater = text; return; }
        if (tts.isSpeaking()) { tts.stop(); return; }
        tts.speak(text.length() > 3900 ? text.substring(0, 3900) : text, TextToSpeech.QUEUE_FLUSH, null, "reply");
    }

    // ---------- views ----------

    private View viewToggle(boolean cards) {
        LinearLayout p = new LinearLayout(this);
        p.setBackground(round(0xFF1A1A1A, 40));
        p.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < 2; i++) {
            final boolean c = i == 1;
            TextView t = label(c ? "Cards" : "Chat", 13, c == cards ? Color.BLACK : Color.WHITE, true);
            t.setPadding(dp(12), dp(5), dp(12), dp(5));
            if (c == cards) t.setBackground(round(0xFFE8EAED, 40));
            t.setOnClickListener(v -> { st.edit().putBoolean("cards", c).apply(); render(); });
            p.addView(t);
        }
        return p;
    }

    private View in(String text) {
        TextView t = label(text, 15, Color.WHITE, false);
        t.setGravity(Gravity.LEFT);
        t.setBackground(round(IN_BUBBLE, 22));
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setLineSpacing(0, 1.1f);
        t.setMaxWidth((int) (W * 0.78));
        t.setOnClickListener(v -> speak(text));
        t.setContentDescription(name + " said: " + text);
        return t;
    }

    private View out(String text, boolean draft) {
        TextView t = label(text, 15, Color.WHITE, false);
        t.setGravity(Gravity.LEFT);
        t.setBackground(round(draft ? 0xFF1D7BF0 : OUT_BUBBLE, 22));
        t.setMaxWidth((int) (W * 0.66));
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (draft) t.setOnClickListener(v -> go(Screen.TYPE));
        return t;
    }

    private View answerCard(String asked, String reply, long at) {
        LinearLayout c = cardBox(EDGE);
        c.addView(label(name + (at > 0 ? " · " + DateFormat.getTimeFormat(this).format(new Date(at)) : ""), 12, MUTED, true), left(0));
        if (asked != null) {
            TextView q = label("You: " + asked, 12, MUTED, false);
            q.setGravity(Gravity.LEFT); q.setMaxLines(2); q.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(q, left(dp(6)));
        }
        TextView body = label(reply, 15, Color.WHITE, false);
        body.setGravity(Gravity.LEFT); body.setLineSpacing(0, 1.1f);
        c.addView(body, left(dp(6)));
        LinearLayout acts = new LinearLayout(this);
        acts.addView(chip("Listen", v -> speak(reply)));
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2); rl.leftMargin = dp(6);
        acts.addView(chip("Reply", v -> dictate()), rl);
        c.addView(acts, row(dp(10)));
        return c;
    }

    /** Approval / question / widget cards: shown read-only; answering them stays in the OpenMausBot app. */
    private View infoCard(JSONObject o, boolean big) {
        String state = o.optString("state", "");
        boolean open = "waiting".equals(state);
        LinearLayout c = cardBox(open ? WARN : EDGE);
        c.addView(label(("widget".equals(o.optString("type")) ? "Card" : "Request") + " from " + name, 12, MUTED, true), left(0));
        TextView title = label(o.optString("title", ""), big ? 15 : 14, Color.WHITE, true);
        title.setGravity(Gravity.LEFT);
        c.addView(title, left(dp(4)));
        String sub = o.optString("sub", "");
        if (!sub.isEmpty()) {
            TextView s = label(sub, 12, MUTED, false);
            s.setGravity(Gravity.LEFT); s.setMaxLines(big ? 8 : 3); s.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(s, left(dp(4)));
        }
        JSONArray opts = o.optJSONArray("opts");
        if (big && opts != null && opts.length() > 0) {
            StringBuilder sb = new StringBuilder("Choices: ");
            for (int i = 0; i < opts.length(); i++) sb.append(i > 0 ? " · " : "").append(opts.optString(i));
            TextView ch = label(sb.toString(), 12, MUTED, false); ch.setGravity(Gravity.LEFT);
            c.addView(ch, left(dp(4)));
        }
        String line = open ? "Waiting for you. Answer it in the OpenMausBot app." : state.isEmpty() ? "" : "Answered: " + state;
        if (!line.isEmpty()) c.addView(label(line, 12, open ? WARN : OK, true), left(dp(6)));
        return c;
    }

    private LinearLayout cardBox(int stroke) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(CARD, 22);
        bg.setStroke(dp(1), stroke);
        c.setBackground(bg);
        c.setPadding(dp(14), dp(12), dp(14), dp(10));
        return c;
    }

    private View botRow(String title, String sub, boolean selected, View.OnClickListener click) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(BTN, 22);
        if (selected) bg.setStroke(dp(2), OUT_BUBBLE);
        c.setBackground(bg);
        c.setPadding(dp(14), dp(9), dp(14), dp(9));
        c.setMinimumHeight(dp(44));
        TextView t = label(title, 15, Color.WHITE, true); t.setGravity(Gravity.LEFT); t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(t, left(0));
        if (sub != null && !sub.isEmpty()) {
            TextView s = label(sub, 12, MUTED, false); s.setGravity(Gravity.LEFT); s.setSingleLine(true); s.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(s, left(dp(1)));
        }
        c.setOnClickListener(click);
        c.setContentDescription(title + (selected ? ", selected" : ""));
        return c;
    }

    private View noticeView() {
        LinearLayout c = cardBox(noticeColor == WARN ? WARN : 0xFF5C3A36);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        c.addView(label(notice, 13, noticeColor, false), row(0));
        if (noticeAction != null) c.addView(chip(noticeActionLabel, v -> noticeAction.run()), row(dp(8)));
        return c;
    }

    private void setNotice(String s, int color, String actionLabel, Runnable action) { notice = s; noticeColor = color; noticeActionLabel = actionLabel; noticeAction = action; }

    private View typing() {
        TextView t = label("• • •", 16, MUTED, true);
        t.setBackground(round(IN_BUBBLE, 22));
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ObjectAnimator a = ObjectAnimator.ofFloat(t, "alpha", 1f, .3f);
        a.setDuration(600); a.setRepeatMode(ValueAnimator.REVERSE); a.setRepeatCount(ValueAnimator.INFINITE); a.start();
        return t;
    }

    private TextView caption(String s) { TextView t = label(s, 12, MUTED, false); t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END); return t; }

    private TextView initials(String n) {
        StringBuilder sb = new StringBuilder();
        for (String w : n.trim().split("\\s+")) if (!w.isEmpty() && sb.length() < 2) sb.append(Character.toUpperCase(w.charAt(0)));
        TextView t = label(sb.toString(), 17, Color.WHITE, true);
        GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(0xFF3B4A6B); g.setStroke(dp(2), 0xFF8AB4F8);
        t.setBackground(g);
        t.setGravity(Gravity.CENTER);
        t.setContentDescription(n + ". Tap to choose another bot.");
        return t;
    }

    private TextView pill(String s, View.OnClickListener click) {
        TextView t = label(s, 15, Color.WHITE, true);
        t.setBackground(round(BTN, 40));
        t.setPadding(dp(16), dp(7), dp(16), dp(7));
        t.setSingleLine(true); t.setEllipsize(TextUtils.TruncateAt.END);
        t.setMaxWidth((int) (W * 0.70));
        t.setOnClickListener(click);
        return t;
    }

    private TextView chip(String s, View.OnClickListener click) {
        TextView t = label(s, 13, Color.WHITE, true);
        t.setBackground(round(BTN, 40));
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setMinHeight(dp(36));
        t.setMaxWidth((int) (W * 0.74));
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(click);
        return t;
    }

    private View circle(int icon, int color, String desc, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(color);
        b.setBackground(g);
        int pad = (int) (W * 0.045);
        b.setPadding(pad, pad, pad, pad);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setContentDescription(desc);
        b.setOnClickListener(click);
        return b;
    }

    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setGravity(Gravity.CENTER_HORIZONTAL);
        return t;
    }

    private static GradientDrawable round(int color, int radiusDp) { GradientDrawable g = new GradientDrawable(); g.setColor(color); g.setCornerRadius(radiusDp * 3); return g; }
    private LinearLayout.LayoutParams row(int top) { LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2); l.gravity = Gravity.CENTER_HORIZONTAL; l.topMargin = top; return l; }
    private LinearLayout.LayoutParams left(int top) { LinearLayout.LayoutParams l = row(top); l.gravity = Gravity.LEFT; return l; }
    private LinearLayout.LayoutParams right(int top) { LinearLayout.LayoutParams l = row(top); l.gravity = Gravity.RIGHT; return l; }
    private LinearLayout.LayoutParams full(int top) { LinearLayout.LayoutParams l = row(top); l.width = -1; return l; }
    private FrameLayout.LayoutParams at(int w, int h, int gravity, int mx, int my) {
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(w, h, gravity);
        l.leftMargin = mx; l.rightMargin = mx;
        if ((gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) l.bottomMargin = my; else l.topMargin = my;
        return l;
    }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }
    private void buzz() { Vibrator v = getSystemService(Vibrator.class); if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE)); }
    private String version() { try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; } }
}
