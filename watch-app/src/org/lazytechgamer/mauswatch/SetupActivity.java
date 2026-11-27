package org.lazytechgamer.mauswatch;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

/**
 * One-time setup from the PC: adb shell am start -n org.lazytechgamer.mauswatch/.SetupActivity --es key ... [--es url ...] [--es bot ...]
 * Guarded by WRITE_SECURE_SETTINGS in the manifest, which only the adb shell and the system hold. Never logs the key.
 */
public class SetupActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Prefs p = new Prefs(this);
        Intent i = getIntent();
        String fx = i.getStringExtra("fixture");   // emulator screen tests only: on | offline | off
        if (fx != null) {
            boolean on = !"off".equals(fx);
            android.content.SharedPreferences mb = getSharedPreferences("multiBot", MODE_PRIVATE);
            android.content.SharedPreferences.Editor ed = mb.edit();
            if (mb.getBoolean("fixture", false) != on) {
                // Entering or leaving demo data: drop every saved thread, draft and message cache so
                // demo conversations never show (or get sent to) in real mode, and real ones never mix into demo.
                boolean cards = mb.getBoolean("cards", false);
                ed.clear().putBoolean("cards", cards);
            }
            ed.putBoolean("fixture", on).putString("fixtureMode", fx).remove("roster").commit();
            Log.i("MausWatch", "MAUSWATCH_FIXTURE " + (on ? fx : "off"));
            startActivity(new Intent(this, BotActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            finish();
            return;
        }
        String url = i.getStringExtra("url"), bot = i.getStringExtra("bot"), key = i.getStringExtra("key");
        String msg;
        try {
            if (url != null && !Prefs.validUrl(Prefs.cleanUrl(url))) throw new IllegalArgumentException("url must be https");
            if (bot != null && !Prefs.BOT_ID.matcher(bot.trim()).matches()) throw new IllegalArgumentException("bad bot id");
            if (url != null) p.setUrl(url);
            if (bot != null) p.setBot(bot);
            if (key != null && key.trim().length() > 0) { p.setKey(key); p.newChat(); }
            msg = "MAUSWATCH_SETUP_OK url=" + p.url() + " bot=" + p.bot() + " key=" + (p.hasKey() ? "stored" : "missing");
            Toast.makeText(this, "MausBot is set up", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            msg = "MAUSWATCH_SETUP_FAILED " + e.getMessage();
            Toast.makeText(this, "Setup failed: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        Log.i("MausWatch", msg);
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}
