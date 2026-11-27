package org.lazytechgamer.mauswatch;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Settings. The Bot API key is stored only encrypted with a non-exportable Android Keystore key. */
final class Prefs {
    static final String DEFAULT_URL = Config.BOT_API_URL;      // set in config.properties
    static final String DEFAULT_BOT = Config.CLASSIC_BOT_ID;   // bot used by "MausBot classic" (direct Bot API)
    static final Pattern BOT_ID = Pattern.compile("[\\w-]{1,128}");
    private static final String ALIAS = "mauswatch-botapi";
    private final SharedPreferences sp;

    Prefs(Context c) { sp = c.getSharedPreferences("mauswatch", Context.MODE_PRIVATE); }

    String url() { return sp.getString("url", DEFAULT_URL); }
    String bot() { return sp.getString("bot", DEFAULT_BOT); }
    boolean autoSpeak() { return sp.getBoolean("autoSpeak", false); }
    String thread() { return sp.getString("thread", null); }
    String lastAsk() { return sp.getString("lastAsk", null); }
    String lastReply() { return sp.getString("lastReply", null); }
    String pendingAsk() { return sp.getString("pendingAsk", null); }
    boolean hasKey() { return sp.contains("keyCt"); }
    boolean configured() { return hasKey() && validUrl(url()) && BOT_ID.matcher(bot()).matches(); }

    static boolean validUrl(String u) {
        if (u == null) return false;
        try { java.net.URL x = new java.net.URL(u); return "https".equals(x.getProtocol()) && x.getHost().length() > 0; }
        catch (Exception e) { return false; }
    }
    static String cleanUrl(String u) {
        u = u.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        return u;
    }

    void setUrl(String u) { sp.edit().putString("url", cleanUrl(u)).apply(); }
    void setBot(String b) { sp.edit().putString("bot", b.trim()).apply(); }
    void setAutoSpeak(boolean on) { sp.edit().putBoolean("autoSpeak", on).apply(); }
    void setThread(String t) { sp.edit().putString("thread", t).apply(); }
    void setPending(String ask) { sp.edit().putString("pendingAsk", ask).apply(); }
    void setExchange(String ask, String reply) {
        sp.edit().putString("lastAsk", ask).putString("lastReply", reply).remove("pendingAsk").apply();
    }
    void newChat() { sp.edit().remove("thread").remove("lastAsk").remove("lastReply").remove("pendingAsk").remove("history").apply(); }

    boolean cardsView() { return sp.getBoolean("cards", false); }
    void setCardsView(boolean on) { sp.edit().putBoolean("cards", on).apply(); }

    /** This chat on the watch, oldest first: [{"r":"me"|"bot","t":text,"at":millis}]. The Bot API returns only the latest reply. */
    org.json.JSONArray history() {
        try { return new org.json.JSONArray(sp.getString("history", "[]")); } catch (Exception e) { return new org.json.JSONArray(); }
    }
    void addHistory(String role, String text) {
        org.json.JSONArray a = history(), out = new org.json.JSONArray();
        try {
            a.put(new org.json.JSONObject().put("r", role).put("t", text).put("at", System.currentTimeMillis()));
            for (int i = Math.max(0, a.length() - 60); i < a.length(); i++) out.put(a.get(i));
        } catch (Exception ignored) { }
        sp.edit().putString("history", out.toString()).apply();
    }

    void forgetKey() { sp.edit().remove("keyCt").remove("keyIv").apply(); }

    void setKey(String key) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, secret());
        byte[] ct = c.doFinal(key.trim().getBytes(StandardCharsets.UTF_8));
        sp.edit().putString("keyCt", Base64.encodeToString(ct, Base64.NO_WRAP))
                .putString("keyIv", Base64.encodeToString(c.getIV(), Base64.NO_WRAP)).apply();
    }

    String key() {
        try {
            String ct = sp.getString("keyCt", null), iv = sp.getString("keyIv", null);
            if (ct == null || iv == null) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) { return null; }
    }

    private static SecretKey secret() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build());
            return kg.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }
}
