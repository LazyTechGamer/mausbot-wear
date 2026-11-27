package org.lazytechgamer.mauswatch;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The phone's "Chat and approvals only" OpenMausBot session, created on this phone (approval prompt or pairing code).
 * Stored only encrypted with a non-exportable Android Keystore key; never sent to the watch, never logged.
 */
final class Session {
    static final String BASE = Config.SERVER_URL;   // OpenMausBot app server (devices / chat API), set in config.properties
    private static final String ALIAS = "mausbot-helper-session";
    private final SharedPreferences sp;

    Session(Context c) { sp = c.getApplicationContext().getSharedPreferences("mausbot-helper", Context.MODE_PRIVATE); }

    boolean paired() { return sp.contains("ct"); }
    String label() { return sp.getString("label", null); }
    long pairedAt() { return sp.getLong("at", 0); }

    void save(String token, String label) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, secret());
        byte[] ct = c.doFinal(token.getBytes(StandardCharsets.UTF_8));
        sp.edit().putString("ct", Base64.encodeToString(ct, Base64.NO_WRAP))
                .putString("iv", Base64.encodeToString(c.getIV(), Base64.NO_WRAP))
                .putString("label", label).putLong("at", System.currentTimeMillis()).apply();
    }

    String token() {
        try {
            String ct = sp.getString("ct", null), iv = sp.getString("iv", null);
            if (ct == null || iv == null) return null;
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, secret(), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(ct, Base64.NO_WRAP)), StandardCharsets.UTF_8);
        } catch (Exception e) { return null; }
    }

    void forget() { sp.edit().clear().apply(); }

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
