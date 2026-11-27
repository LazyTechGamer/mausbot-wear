package org.lazytechgamer.mauswatch;

import android.app.Activity;
import android.os.Bundle;
import com.google.android.wearable.compat.WearableActivityController;

/**
 * Wear OS ambient (always-on) support through the watch's built-in shared library
 * (com.google.android.wearable, the same controller AndroidX's ambient support uses). Nothing is bundled:
 * if the library is missing, attach() returns null and the app simply has no ambient screen.
 */
final class Ambient {
    interface Listener { void enter(boolean burnInProtection); void update(); void exit(); }

    private final WearableActivityController c;

    private Ambient(WearableActivityController c) { this.c = c; }

    static Ambient attach(Activity a, Listener l) {
        try {
            WearableActivityController c = new WearableActivityController("MausWatch", a, new WearableActivityController.AmbientCallback() {
                @Override public void onEnterAmbient(Bundle details) {
                    l.enter(details != null && details.getBoolean(WearableActivityController.EXTRA_BURN_IN_PROTECTION, false));
                }
                @Override public void onUpdateAmbient() { l.update(); }
                @Override public void onExitAmbient() { l.exit(); }
            });
            c.setAmbientEnabled();
            return new Ambient(c);
        } catch (Throwable t) {   // NoClassDefFoundError / RuntimeException on devices without the library
            return null;
        }
    }

    void onCreate() { try { c.onCreate(); } catch (Throwable ignored) { } }
    void onResume() { try { c.onResume(); } catch (Throwable ignored) { } }
    void onPause() { try { c.onPause(); } catch (Throwable ignored) { } }
    void onStop() { try { c.onStop(); } catch (Throwable ignored) { } }
    void onDestroy() { try { c.onDestroy(); } catch (Throwable ignored) { } }
}
