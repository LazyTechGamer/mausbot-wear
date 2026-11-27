package org.lazytechgamer.mauswatch;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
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
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * MausBot on the wrist: avatar home, dark round-screen conversation (or Cards), bottom keyboard / avatar / mic,
 * review-then-send, the real reply from the OpenMausBot Bot API, follow-ups in the same thread, optional read-aloud,
 * and a dimmed-avatar ambient screen with a split clock.
 */
public class MainActivity extends Activity implements TextToSpeech.OnInitListener {
    private static final int REQ_SPEECH = 1;
    private static final int SEND_WAIT_S = 25;
    private static final long POLL_MS = 3000, GIVE_UP_MS = 6 * 60 * 1000;
    private static final int BLACK = 0xFF000000, IN_BUBBLE = 0xFF1F1F1F, OUT_BUBBLE = 0xFF0B6BDE, BTN = 0xFF262626,
            BTN_HOME = 0xB0666058, MUTED = 0xFF9AA0A6, WARN = 0xFFFFC166, ERR = 0xFFFFB4A9;

    private enum Screen { HOME, CONVO, TYPE, SETTINGS }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Prefs p;
    private FrameLayout root, ambient;
    private TextView ambHour, ambMin;
    private ImageView ambMascot;
    private Screen screen = Screen.HOME;
    private String draft;               // reviewed words waiting for Send
    private String inFlight;            // sent, waiting for the reply
    private boolean inFlightLogged;     // inFlight already saved to history (MausBot accepted it)
    private String notice;              // problem / approval line shown in the conversation
    private boolean noticeIsApproval, working, voiceMode;
    private Runnable retry;
    private int gen;
    private TextToSpeech tts;
    private boolean ttsReady;
    private String speakWhenReady;
    private Ambient amb;
    private int W;

    // ---------- lifecycle ----------

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = new Prefs(this);
        W = getResources().getDisplayMetrics().widthPixels;
        root = new FrameLayout(this);
        root.setBackgroundColor(BLACK);
        setContentView(root);
        buildAmbient();
        amb = Ambient.attach(this, new Ambient.Listener() {
            @Override public void enter(boolean burnIn) { showAmbient(true, burnIn); }
            @Override public void update() { tickClock(); }
            @Override public void exit() { showAmbient(false, false); }
        });
        if (amb != null) amb.onCreate();
    }

    @Override protected void onResume() {
        super.onResume();
        if (amb != null) amb.onResume();
        if (working) return;
        if (p.pendingAsk() != null && p.thread() != null && p.configured()) {
            inFlight = p.pendingAsk();
            inFlightLogged = true;
            working = true;
            screen = Screen.CONVO;
            render();
            poll(++gen, System.currentTimeMillis());
        } else if (screen != Screen.TYPE && screen != Screen.SETTINGS) {
            render();
        }
    }

    @Override protected void onPause() { if (amb != null) amb.onPause(); super.onPause(); }
    @Override protected void onStop() { if (amb != null) amb.onStop(); super.onStop(); }

    @Override protected void onDestroy() {
        gen++;
        if (amb != null) amb.onDestroy();
        if (tts != null) tts.shutdown();
        io.shutdownNow();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (screen == Screen.TYPE || screen == Screen.SETTINGS) { go(Screen.CONVO); return; }
        if (screen == Screen.CONVO && draft != null) { draft = null; render(); return; }
        if (screen == Screen.CONVO) { go(Screen.HOME); return; }
        super.onBackPressed();
    }

    private void go(Screen s) { screen = s; render(); }

    private void render() {
        root.removeAllViews();
        if (!p.configured() && screen != Screen.SETTINGS) screen = Screen.HOME;
        switch (screen) {
            case HOME: renderHome(); break;
            case CONVO: renderConvo(); break;
            case TYPE: renderType(); break;
            case SETTINGS: renderSettings(); break;
        }
        root.addView(ambient);
        noFocusBox(root);
        keepAwake(working);
    }

    // The system draws a grey box around the focused view after key/rotary navigation; touch feedback is enough here.
    private static void noFocusBox(View v) {
        v.setDefaultFocusHighlightEnabled(false);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) noFocusBox(g.getChildAt(i));
        }
    }

    // ---------- home: the avatar ----------

    private void renderHome() {
        ImageView m = mascot(R.drawable.mascot);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams((int) (W * 0.62), (int) (W * 0.62), Gravity.CENTER_HORIZONTAL);
        lp.topMargin = (int) (W * 0.10);
        root.addView(m, lp);
        if (!p.configured()) {
            TextView t = label("Tap to set up MausBot", 14, Color.WHITE, true);
            t.setBackground(round(BTN_HOME, 40));
            t.setPadding(dp(14), dp(8), dp(14), dp(8));
            t.setOnClickListener(v -> go(Screen.SETTINGS));
            root.addView(t, at(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, (int) (W * 0.13)));
            m.setOnClickListener(v -> go(Screen.SETTINGS));
            return;
        }
        m.setOnClickListener(v -> go(Screen.CONVO));
        m.setOnLongClickListener(v -> { go(Screen.SETTINGS); return true; });
        int s = (int) (W * 0.20);
        // voice mode: dictate, and the reply is read aloud
        root.addView(circle(R.drawable.ic_speaker, BTN_HOME, "Voice chat, replies read aloud", v -> { voiceMode = true; go(Screen.CONVO); dictate(); }),
                at(s, s, Gravity.BOTTOM | Gravity.LEFT, (int) (W * 0.17), (int) (W * 0.11)));
        root.addView(circle(R.drawable.ic_chat, BTN_HOME, "Conversation", v -> go(Screen.CONVO)),
                at(s, s, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, (int) (W * 0.03)));
        root.addView(circle(R.drawable.ic_mic, BTN_HOME, "Talk", v -> { voiceMode = false; go(Screen.CONVO); dictate(); }),
                at(s, s, Gravity.BOTTOM | Gravity.RIGHT, (int) (W * 0.17), (int) (W * 0.11)));
    }

    // ---------- conversation / cards ----------

    private void renderConvo() {
        boolean cards = p.cardsView();
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setVerticalFadingEdgeEnabled(false);
        sv.setFocusable(true);
        sv.setFocusableInTouchMode(true);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int side = (int) (W * 0.09);
        list.setPadding(side, (int) (W * 0.10), side, (int) (W * 0.36));
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));

        list.addView(viewToggle(cards), row(Gravity.CENTER_HORIZONTAL, 0));

        JSONArray h = p.history();
        if (h.length() == 0 && inFlight == null && draft == null) {
            TextView hint = label("Tap the mic and ask MausBot anything.", 15, MUTED, false);
            list.addView(hint, row(Gravity.CENTER_HORIZONTAL, dp(18)));
        }
        String lastMe = null;
        for (int i = 0; i < h.length(); i++) {
            JSONObject o = h.optJSONObject(i);
            if (o == null) continue;
            String r = o.optString("r"), t = o.optString("t");
            long at = o.optLong("at");
            if (cards) {
                if ("me".equals(r)) { lastMe = t; continue; }
                LinearLayout.LayoutParams cl = row(Gravity.CENTER_HORIZONTAL, dp(10));
                cl.width = -1;
                list.addView(card(lastMe, t, at), cl);
                lastMe = null;
            } else {
                list.addView("me".equals(r) ? outBubble(t, false) : inBubble(t), row("me".equals(r) ? Gravity.RIGHT : Gravity.LEFT, dp(8)));
            }
        }
        if (cards && lastMe != null)
            list.addView(caption("You: " + lastMe), row(Gravity.RIGHT, dp(8)));
        if (inFlight != null) {
            // once MausBot accepted it, the question is already in history; don't draw it twice
            if (!inFlightLogged) {
                if (cards) list.addView(caption("You: " + inFlight), row(Gravity.RIGHT, dp(10)));
                else list.addView(outBubble(inFlight, false), row(Gravity.RIGHT, dp(8)));
            }
            if (working) list.addView(typing(), row(Gravity.LEFT, dp(8)));
        }
        if (notice != null) list.addView(noticeView(), row(Gravity.CENTER_HORIZONTAL, dp(10)));
        if (draft != null) list.addView(outBubble(draft, true), row(Gravity.RIGHT, dp(8)));
        final View lastMsg = list.getChildAt(list.getChildCount() - 1);

        // footer sits a bar-height below the newest message so it never peeks out behind the controls
        if (draft == null && !working) list.addView(footer(), row(Gravity.CENTER_HORIZONTAL, (int) (W * 0.30)));

        // bottom bar: keyboard | avatar | mic   — or while reviewing:  ✕ | avatar | ↑
        View fade = new View(this);
        fade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{BLACK, BLACK, 0x00000000}));
        root.addView(fade, at(-1, (int) (W * 0.34), Gravity.BOTTOM, 0, 0));
        int s = (int) (W * 0.17);
        int y = (int) (W * 0.09);
        boolean review = draft != null;
        View left = review ? circle(R.drawable.ic_close, BTN, "Cancel", v -> { draft = null; render(); })
                : circle(R.drawable.ic_keyboard, BTN, "Type", v -> go(Screen.TYPE));
        View right = review ? circle(R.drawable.ic_send, OUT_BUBBLE, "Send", v -> send(draft))
                : circle(R.drawable.ic_mic, BTN, "Talk", v -> dictate());
        left.setEnabled(!working); right.setEnabled(!working);
        left.setAlpha(working ? 0.35f : 1f); right.setAlpha(working ? 0.35f : 1f);
        root.addView(left, at(s, s, Gravity.BOTTOM | Gravity.LEFT, (int) (W * 0.20), y));
        root.addView(right, at(s, s, Gravity.BOTTOM | Gravity.RIGHT, (int) (W * 0.20), y));
        ImageView av = mascot(R.drawable.mascot);
        av.setContentDescription("MausBot home");
        av.setOnClickListener(v -> go(Screen.HOME));
        root.addView(av, at((int) (W * 0.22), (int) (W * 0.22), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL, 0, -(int) (W * 0.015)));
        if (working) {
            ObjectAnimator a = ObjectAnimator.ofFloat(av, "alpha", 1f, 0.35f);
            a.setDuration(700); a.setRepeatMode(ValueAnimator.REVERSE); a.setRepeatCount(ValueAnimator.INFINITE); a.start();
        }
        final boolean empty = h.length() == 0 && inFlight == null && draft == null && notice == null;
        // land on the newest message (just above the bottom bar); the footer chips stay one scroll further down
        sv.post(() -> {
            if (empty) sv.scrollTo(0, 0);
            else sv.scrollTo(0, Math.max(0, lastMsg.getBottom() - (sv.getHeight() - (int) (W * 0.33))));
            sv.requestFocus();
        });
    }

    private View viewToggle(boolean cards) {
        LinearLayout pill = new LinearLayout(this);
        pill.setBackground(round(0xFF1A1A1A, 40));
        pill.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < 2; i++) {
            final boolean c = i == 1;
            TextView t = label(c ? "Cards" : "Chat", 13, c == cards ? Color.BLACK : Color.WHITE, true);
            t.setPadding(dp(12), dp(5), dp(12), dp(5));
            if (c == cards) t.setBackground(round(0xFFE8EAED, 40));
            t.setOnClickListener(v -> { p.setCardsView(c); render(); });
            pill.addView(t);
        }
        return pill;
    }

    private View inBubble(String text) {
        TextView t = label(text, 16, Color.WHITE, false);
        t.setGravity(Gravity.LEFT);
        t.setBackground(round(IN_BUBBLE, 22));
        t.setPadding(dp(14), dp(12), dp(14), dp(12));
        t.setLineSpacing(0, 1.1f);
        t.setMaxWidth((int) (W * 0.80));
        t.setOnClickListener(v -> speakToggle(text));
        t.setContentDescription("MausBot said: " + text + ". Tap to read aloud.");
        return t;
    }

    private View outBubble(String text, boolean isDraft) {
        TextView t = label(text, 16, Color.WHITE, false);
        t.setGravity(Gravity.LEFT);
        t.setBackground(round(isDraft ? 0xFF1D7BF0 : OUT_BUBBLE, 22));
        t.setMaxWidth((int) (W * 0.66));
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        if (isDraft) t.setOnClickListener(v -> go(Screen.TYPE));   // tap the draft to edit it
        return t;
    }

    private View card(String asked, String reply, long at) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = round(0xFF1C1C1E, 22);
        bg.setStroke(dp(1), 0xFF333336);
        c.setBackground(bg);
        c.setPadding(dp(14), dp(12), dp(14), dp(10));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mini = mascot(R.drawable.mascot);
        head.addView(mini, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView who = label("MausBot · " + DateFormat.getTimeFormat(this).format(new Date(at)), 12, MUTED, true);
        LinearLayout.LayoutParams wl = new LinearLayout.LayoutParams(-2, -2);
        wl.leftMargin = dp(6);
        head.addView(who, wl);
        c.addView(head);
        if (asked != null) {
            TextView q = label("You: " + asked, 12, MUTED, false);
            q.setGravity(Gravity.LEFT); q.setMaxLines(2); q.setEllipsize(TextUtils.TruncateAt.END);
            c.addView(q, row(Gravity.LEFT, dp(6)));
        }
        TextView body = label(reply, 15, Color.WHITE, false);
        body.setGravity(Gravity.LEFT);
        body.setLineSpacing(0, 1.1f);
        c.addView(body, row(Gravity.LEFT, dp(6)));
        LinearLayout acts = new LinearLayout(this);
        TextView l = (TextView) chip("Listen", v -> speakToggle(reply));
        l.setSingleLine(true);
        acts.addView(l);
        TextView r = (TextView) chip("Reply", v -> dictate());
        r.setSingleLine(true);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
        rl.leftMargin = dp(6);
        acts.addView(r, rl);
        c.addView(acts, row(Gravity.CENTER_HORIZONTAL, dp(10)));
        return c;
    }

    private View caption(String s) {
        TextView t = label(s, 12, MUTED, false);
        t.setMaxLines(2); t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    private View typing() {
        TextView t = label("• • •", 16, MUTED, true);
        t.setBackground(round(IN_BUBBLE, 22));
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        ObjectAnimator a = ObjectAnimator.ofFloat(t, "alpha", 1f, 0.3f);
        a.setDuration(600); a.setRepeatMode(ValueAnimator.REVERSE); a.setRepeatCount(ValueAnimator.INFINITE); a.start();
        return t;
    }

    private View noticeView() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = round(0xFF1C1C1E, 22);
        bg.setStroke(dp(1), noticeIsApproval ? WARN : 0xFF5C3A36);
        c.setBackground(bg);
        c.setPadding(dp(12), dp(10), dp(12), dp(10));
        TextView nt = label(notice, 14, noticeIsApproval ? WARN : ERR, false);
        c.addView(nt, new LinearLayout.LayoutParams((int) (W * 0.66), -2));
        if (retry != null) c.addView(chip(noticeIsApproval ? "Check again" : "Try again", v -> retry.run()), row(Gravity.CENTER_HORIZONTAL, dp(8)));
        return c;
    }

    private View footer() {
        LinearLayout f = new LinearLayout(this);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setGravity(Gravity.CENTER_HORIZONTAL);
        if (p.thread() != null || p.history().length() > 0)
            f.addView(chip("New chat", v -> { stopSpeaking(); p.newChat(); notice = null; retry = null; render(); }), row(Gravity.CENTER_HORIZONTAL, 0));
        f.addView(chip("Read replies aloud: " + (p.autoSpeak() ? "On" : "Off"), v -> { p.setAutoSpeak(!p.autoSpeak()); render(); }), row(Gravity.CENTER_HORIZONTAL, dp(6)));
        f.addView(chip("Settings", v -> go(Screen.SETTINGS)), row(Gravity.CENTER_HORIZONTAL, dp(6)));
        return f;
    }

    // ---------- typing / settings ----------

    private void renderType() {
        LinearLayout box = column();
        box.addView(label("Message for MausBot", 14, MUTED, true));
        EditText e = input(draft == null ? "" : draft, false);
        e.setSingleLine(false);
        e.setMaxLines(5);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setOnEditorActionListener((v, id, ev) -> { useTyped(e); return true; });
        box.addView(e, row(Gravity.CENTER_HORIZONTAL, dp(8)));
        box.addView(chip("Done", v -> useTyped(e)), row(Gravity.CENTER_HORIZONTAL, dp(10)));
        box.addView(chip("Cancel", v -> go(Screen.CONVO)), row(Gravity.CENTER_HORIZONTAL, dp(6)));
        e.requestFocus();
        e.postDelayed(() -> { InputMethodManager im = getSystemService(InputMethodManager.class); if (im != null) im.showSoftInput(e, 0); }, 250);
    }

    private void useTyped(EditText e) {
        String t = e.getText().toString().trim();
        draft = t.isEmpty() ? null : t;
        voiceMode = false;
        go(Screen.CONVO);
    }

    private void renderSettings() {
        LinearLayout box = column();
        box.addView(label("Settings", 17, Color.WHITE, true));
        box.addView(label("Server address", 12, MUTED, true), row(Gravity.CENTER_HORIZONTAL, dp(10)));
        EditText url = input(p.url(), false);
        box.addView(url, row(Gravity.CENTER_HORIZONTAL, dp(2)));
        box.addView(label("Bot ID", 12, MUTED, true), row(Gravity.CENTER_HORIZONTAL, dp(8)));
        EditText bot = input(p.bot(), false);
        box.addView(bot, row(Gravity.CENTER_HORIZONTAL, dp(2)));
        box.addView(label(p.hasKey() ? "Bot API key (saved; blank keeps it)" : "Bot API key", 12, MUTED, true), row(Gravity.CENTER_HORIZONTAL, dp(8)));
        EditText key = input("", true);
        box.addView(key, row(Gravity.CENTER_HORIZONTAL, dp(2)));
        box.addView(chip("Save", v -> {
            String u = Prefs.cleanUrl(url.getText().toString()), bt = bot.getText().toString().trim();
            if (!Prefs.validUrl(u)) { toast("The address must start with https://"); return; }
            if (!Prefs.BOT_ID.matcher(bt).matches()) { toast("That bot ID doesn't look right."); return; }
            boolean changed = !u.equals(p.url()) || !bt.equals(p.bot());
            p.setUrl(u); p.setBot(bt);
            String k = key.getText().toString().trim();
            try { if (k.length() > 0) { p.setKey(k); changed = true; } } catch (Exception ex) { toast("Couldn't store the key securely."); return; }
            if (changed) { p.newChat(); notice = null; }
            go(p.configured() ? Screen.CONVO : Screen.HOME);
        }), row(Gravity.CENTER_HORIZONTAL, dp(12)));
        if (p.hasKey()) box.addView(chip("Forget key", v -> { p.forgetKey(); p.newChat(); go(Screen.HOME); }), row(Gravity.CENTER_HORIZONTAL, dp(6)));
        box.addView(chip("Back", v -> go(p.configured() ? Screen.CONVO : Screen.HOME)), row(Gravity.CENTER_HORIZONTAL, dp(6)));
        box.addView(label("v" + versionName(), 11, MUTED, false), row(Gravity.CENTER_HORIZONTAL, dp(8)));
    }

    // ---------- dictation ----------

    private void dictate() {
        if (working) return;
        stopSpeaking();
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, p.thread() != null ? "Follow up" : "Ask MausBot");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (ActivityNotFoundException e) {
            toast("Voice input isn't available, so type instead.");
            go(Screen.TYPE);
        }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_SPEECH) return;
        if (res == RESULT_OK && data != null) {
            ArrayList<String> words = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (words != null && !words.isEmpty() && words.get(0).trim().length() > 0) {
                draft = words.get(0).trim();      // review first: ✕ cancels, ↑ sends
                screen = Screen.CONVO;
                render();
            }
        }
    }

    // ---------- send / poll ----------

    private void send(String raw) {
        if (raw == null || working) return;
        String text = raw.trim();
        if (text.isEmpty()) return;
        if (text.length() > 20000) text = text.substring(0, 20000);
        Api api = api();
        if (api == null) { setNotice("The saved key can't be read. Enter it again in Settings.", false, () -> go(Screen.SETTINGS)); render(); return; }
        final String ask = text, thread = p.thread();
        final int my = ++gen;
        draft = null; notice = null; retry = null;
        inFlight = ask; inFlightLogged = false; working = true;
        render();
        io.execute(() -> {
            Api.Result r = api.send(ask, thread, SEND_WAIT_S);
            ui.post(() -> handle(my, r, thread, true, System.currentTimeMillis()));
        });
    }

    private void poll(int my, long since) {
        String thread = p.thread();
        Api api = api();
        if (thread == null || api == null) { working = false; inFlight = null; render(); return; }
        ui.postDelayed(() -> {
            if (my != gen) return;
            io.execute(() -> {
                Api.Result r = api.poll(thread);
                ui.post(() -> handle(my, r, thread, false, since));
            });
        }, POLL_MS);
    }

    private void handle(int my, Api.Result r, String sentThread, boolean fromSend, long since) {
        if (my != gen || isFinishing()) return;
        if (r.thread != null) p.setThread(r.thread);
        boolean accepted = r.code == 200 || r.code == 202;
        if (fromSend && accepted && inFlight != null && !inFlightLogged) { p.addHistory("me", inFlight); inFlightLogged = true; }
        if (r.hasReply()) {
            String reply = tidy(r.reply);
            if (reply.isEmpty()) reply = "(MausBot finished without a written reply.)";
            p.addHistory("bot", reply);
            p.setExchange(inFlight, reply);
            inFlight = null; working = false;
            buzz();
            render();
            if (p.autoSpeak() || voiceMode) speak(reply);
            return;
        }
        if (r.code == 202 && "working".equals(r.status)) {
            p.setPending(inFlight);
            if (System.currentTimeMillis() - since > GIVE_UP_MS) {
                working = false;
                setNotice("MausBot is still working on it.", true, this::checkAgain);
                inFlight = null; render(); return;
            }
            if (fromSend) render();
            poll(my, since);
            return;
        }
        if (r.code == 202 && "needs_approval".equals(r.status)) {
            p.setPending(inFlight);
            working = false; inFlight = null;
            buzz();
            setNotice("MausBot is waiting for your approval in the MausBot app.", true, this::checkAgain);
            render();
            return;
        }
        working = false;
        final String again = inFlight;
        inFlight = null;
        p.setPending(null);
        if (r.code == 404 && sentThread != null) {
            p.setThread(null);
            draft = again;
            setNotice("That chat has ended. Send again to start a new one.", false, null);
            render();
            return;
        }
        String why;
        switch (r.code) {
            case -1: why = r.error != null && r.error.startsWith("helper:")
                    ? "The MausBot helper on your phone didn't answer. Open it once on your phone, then try again."
                    : r.error != null && r.error.startsWith("phone:")
                    ? "Your phone can't reach MausBot. Check that Tailscale is on on your phone."
                    : "Can't reach MausBot. Install the MausBot helper on your phone and keep the phone nearby."; break;
            case 401: why = "MausBot didn't accept the key. Run setup again with the current key."; break;
            case 403: why = "MausBot refused: " + r.error; break;
            case 409: why = "working".equals(r.status) ? "MausBot is still answering your last message. This one wasn't sent." : "MausBot is busy. Try again in a moment."; break;
            case 429: why = "Too many messages this minute. Wait a moment."; break;
            case 502: why = "MausBot couldn't answer that. Details are in the MausBot app."; break;
            default:  why = "Something went wrong (" + r.error + ")."; break;
        }
        draft = again;   // keep the words so ↑ can resend
        setNotice(why, false, null);
        render();
    }

    private void checkAgain() {
        notice = null; retry = null;
        inFlight = p.pendingAsk();
        inFlightLogged = true;
        working = true;
        render();
        poll(++gen, System.currentTimeMillis());
    }

    private void setNotice(String s, boolean approval, Runnable again) { notice = s; noticeIsApproval = approval; retry = again; }

    private Api api() { String k = p.key(); return k == null ? null : new Api(this, p.url(), p.bot(), k); }

    // ---------- speech out ----------

    @Override public void onInit(int status) {
        ttsReady = status == TextToSpeech.SUCCESS;
        if (ttsReady && speakWhenReady != null) speak(speakWhenReady);
        speakWhenReady = null;
    }

    private void speak(String text) {
        if (tts == null) { speakWhenReady = text; tts = new TextToSpeech(this, this); return; }
        if (!ttsReady) { speakWhenReady = text; return; }
        tts.setLanguage(Locale.getDefault());
        tts.speak(text.length() > 3900 ? text.substring(0, 3900) : text, TextToSpeech.QUEUE_FLUSH, null, "reply");
    }

    private void speakToggle(String text) { if (tts != null && ttsReady && tts.isSpeaking()) tts.stop(); else speak(text); }
    private void stopSpeaking() { if (tts != null && ttsReady) tts.stop(); }

    // ---------- ambient: dimmed avatar + split clock ----------

    private void buildAmbient() {
        ambient = new FrameLayout(this);
        ambient.setBackgroundColor(BLACK);
        ambient.setVisibility(View.GONE);
        ambMascot = mascot(R.drawable.mascot_dim);
        ambient.addView(ambMascot, at((int) (W * 0.66), (int) (W * 0.66), Gravity.CENTER, 0, 0));
        ambHour = label("", 30, 0xFFBDBDBD, false);
        ambMin = label("", 30, 0xFFBDBDBD, false);
        ambient.addView(ambHour, at(-2, -2, Gravity.CENTER_VERTICAL | Gravity.LEFT, (int) (W * 0.03), 0));
        ambient.addView(ambMin, at(-2, -2, Gravity.CENTER_VERTICAL | Gravity.RIGHT, (int) (W * 0.03), 0));
    }

    private void showAmbient(boolean on, boolean burnIn) {
        ambient.setVisibility(on ? View.VISIBLE : View.GONE);
        if (on) {
            ambient.bringToFront();
            tickClock();
            int shift = burnIn ? dp(4) : 0;
            ambient.setTranslationX(shift * ((System.currentTimeMillis() / 60000) % 3 - 1));
        } else {
            ambient.setTranslationX(0);
        }
    }

    private void tickClock() {
        Calendar c = Calendar.getInstance();
        int h = c.get(DateFormat.is24HourFormat(this) ? Calendar.HOUR_OF_DAY : Calendar.HOUR);
        if (!DateFormat.is24HourFormat(this) && h == 0) h = 12;
        ambHour.setText(String.format(Locale.US, "%02d", h));
        ambMin.setText(String.format(Locale.US, "%02d", c.get(Calendar.MINUTE)));
    }

    // ---------- helpers ----------

    static String tidy(String s) {
        if (s == null) return "";
        return s.replaceAll("\\[([^\\]]+)\\]\\((?:[^)]+)\\)", "$1")
                .replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("\\*\\*|__|`", "")
                .replaceAll("(?m)^\\s*[-*]\\s+", "• ")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
    }

    private void buzz() {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(90, VibrationEffect.DEFAULT_AMPLITUDE));
    }

    private void keepAwake(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private String versionName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }

    private void toast(String s) { android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show(); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private static GradientDrawable round(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusDp * 3);
        return g;
    }

    private FrameLayout.LayoutParams at(int w, int h, int gravity, int marginX, int marginBottomOrY) {
        FrameLayout.LayoutParams l = new FrameLayout.LayoutParams(w, h, gravity);
        l.leftMargin = marginX; l.rightMargin = marginX;
        if ((gravity & Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) l.bottomMargin = marginBottomOrY; else l.topMargin = marginBottomOrY;
        return l;
    }

    private LinearLayout.LayoutParams row(int gravity, int top) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-2, -2);
        l.gravity = gravity;
        l.topMargin = top;
        return l;
    }

    private LinearLayout column() {
        ScrollView sv = new ScrollView(this);
        sv.setFocusable(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(W / 8, (int) (W * 0.13), W / 8, W / 4);
        sv.addView(box, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));
        return box;
    }

    private ImageView mascot(int res) {
        ImageView m = new ImageView(this);
        m.setImageResource(res);
        m.setScaleType(ImageView.ScaleType.FIT_CENTER);
        m.setContentDescription("MausBot");
        return m;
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

    private View chip(String s, View.OnClickListener click) {
        TextView t = label(s, 13, Color.WHITE, true);
        t.setBackground(round(BTN, 40));
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setMinHeight(dp(36));
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(click);
        return t;
    }

    private View circle(int icon, int color, String desc, View.OnClickListener click) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        b.setBackground(g);
        int pad = (int) (W * 0.045);
        b.setPadding(pad, pad, pad, pad);
        b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setContentDescription(desc);
        b.setOnClickListener(click);
        return b;
    }

    private EditText input(String value, boolean secret) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setInputType(secret ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        e.setBackground(round(IN_BUBBLE, 8));
        e.setPadding(dp(10), dp(8), dp(10), dp(8));
        e.setMinWidth((int) (W * 0.7));
        return e;
    }
}
