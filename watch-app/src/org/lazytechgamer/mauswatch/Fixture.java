package org.lazytechgamer.mauswatch;

import android.content.Context;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Demo data for screen tests on an emulator. Turned on only through SetupActivity (adb-only) with
 * --es fixture on|offline|off; the screens then say "Demo data". It answers the same requests the phone helper does,
 * in the helper's format, and never touches the network or any account.
 */
final class Fixture {
    private static final String PX = BotActivity.START_BOT.isEmpty() ? "demo-assistant" : BotActivity.START_BOT,
            MB = "demo-helper", RS = "demo-research", LOCKED = "fixture-locked-bot";
    private static final Map<String, JSONArray> threads = new HashMap<>();
    private static final Map<String, String> owner = new HashMap<>();
    private static final Map<String, Integer> busyPolls = new HashMap<>();
    private static final Map<String, String> sentIds = new HashMap<>();
    private static int next = 1;

    static synchronized JSONObject exchange(Context ctx, JSONObject req) throws Exception {
        Thread.sleep(250);
        if ("offline".equals(ctx.getSharedPreferences("multiBot", Context.MODE_PRIVATE).getString("fixtureMode", ""))) return null;
        seed();
        String op = req.optString("op"), bot = req.optString("bot"), t = req.optString("thread");
        if (LOCKED.equals(bot)) return new JSONObject().put("code", 403).put("error", "not shared with this account");
        if (!t.isEmpty() && !bot.equals(owner.get(t))) return new JSONObject().put("code", 403).put("error", "Conversation unavailable");
        switch (op) {
            case "bots": {
                JSONArray out = new JSONArray();
                out.put(bot(PX, "Assistant", "General", false, "px-1", "Weekend plan"));
                out.put(bot(MB, "MausBot", "General", false, "mb-1", "Grocery list"));
                out.put(bot(RS, "Research", "General", true, null, null));
                out.put(bot(LOCKED, "Shared Bot (no access)", "Other team", false, null, null));
                return new JSONObject().put("code", 200).put("bots", out);
            }
            case "messages": return new JSONObject().put("code", 200).put("thread", t).put("messages", threads.get(t));
            case "newThread": {
                String id = "fx-" + (next++);
                threads.put(id, new JSONArray()); owner.put(id, bot);
                return new JSONObject().put("code", 200).put("bot", bot).put("thread", id);
            }
            case "send": {
                String sid = req.optString("sendId");
                if (sentIds.containsKey(sid)) return new JSONObject().put("code", 202).put("thread", t).put("msgId", sentIds.get(sid));
                String mid = "m" + (next++);
                sentIds.put(sid, mid);
                threads.get(t).put(msg(mid, "me", req.optString("text")));
                busyPolls.put(t, 1);
                return new JSONObject().put("code", 202).put("bot", bot).put("thread", t).put("msgId", mid);
            }
            case "job": {
                Integer n = busyPolls.get(t);
                if (n != null && n > 0) { busyPolls.put(t, n - 1); return new JSONObject().put("code", 200).put("busy", true); }
                if (n != null) {
                    busyPolls.remove(t);
                    JSONArray m = threads.get(t);
                    String asked = m.getJSONObject(m.length() - 1).optString("t");
                    String who = PX.equals(bot) ? "Assistant" : MB.equals(bot) ? "MausBot" : "Research";
                    m.put(msg("r" + (next++), "bot", who + " (demo) got: “" + asked + "”. " + (m.length() > 2 ? "This is a follow-up in the same conversation." : "This is a new conversation.")));
                }
                return new JSONObject().put("code", 200).put("busy", false);
            }
            default: return new JSONObject().put("code", 400).put("error", "unknown request");
        }
    }

    private static void seed() throws Exception {
        if (!threads.isEmpty()) return;
        JSONArray px = new JSONArray();
        px.put(msg("a", "me", "What's left on the weekend plan?"));
        px.put(msg("b", "bot", "Two things: confirm Saturday's dinner reservation, and pick up the watch charger."));
        px.put(new JSONObject().put("id", "c").put("k", "card").put("type", "approval").put("title", "Create routine “Weekend reminder”?")
                .put("sub", "Runs Saturday at 9:00 AM Eastern and posts a reminder in this chat.").put("state", "waiting")
                .put("opts", new JSONArray().put("Allow").put("Deny")).put("at", now()));
        threads.put("px-1", px); owner.put("px-1", PX);
        JSONArray mb = new JSONArray();
        mb.put(msg("d", "me", "Add oat milk to the grocery list"));
        mb.put(msg("e", "bot", "Added oat milk. The list now has 6 items."));
        mb.put(new JSONObject().put("id", "f").put("k", "card").put("type", "widget").put("title", "Grocery list")
                .put("sub", "Oat milk · Eggs · Rice · Apples · Coffee · Bread").put("state", "").put("at", now()));
        threads.put("mb-1", mb); owner.put("mb-1", MB);
    }

    private static JSONObject bot(String id, String name, String sec, boolean busy, String tid, String title) throws Exception {
        JSONArray ts = new JSONArray();
        if (tid != null) ts.put(new JSONObject().put("id", tid).put("title", title).put("at", now()));
        return new JSONObject().put("id", id).put("name", name).put("section", sec).put("busy", busy).put("threads", ts);
    }

    private static JSONObject msg(String id, String r, String t) throws Exception {
        return new JSONObject().put("id", id).put("r", r).put("t", t).put("at", now());
    }

    private static long now() { return System.currentTimeMillis(); }
}
