package voicechat;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;

/** Application class named in the manifest. Hooks the game activity without touching the game's own code. */
public class VoiceApp extends Application implements Application.ActivityLifecycleCallbacks {
    private VoiceOverlay overlay;

    @Override public void onCreate() {
        super.onCreate();
        try {
            Diag.init(this);
            registerActivityLifecycleCallbacks(this);
            Diag.toast("Voice mod loaded");
        } catch (Throwable t) { Diag.err("app onCreate", t); }
    }

    private static boolean isGame(Activity a) { return a.getClass().getName().equals("com.mojang.minecraftpe.MainActivity"); }

    public void onActivityCreated(Activity a, Bundle b) { Diag.log("activity created: " + a.getClass().getName()); }
    public void onActivityStarted(Activity a) { }
    public void onActivityResumed(Activity a) {
        Diag.log("activity resumed: " + a.getClass().getName());
        if (!isGame(a)) return;
        try {
            if (overlay == null) overlay = new VoiceOverlay(a);
            overlay.onResume();
            Updater.maybeCheck(a, false);
        } catch (Throwable t) { Diag.err("overlay resume", t); Diag.toast("Voice mod error: " + t); }
    }
    public void onActivityPaused(Activity a) { if (isGame(a) && overlay != null) try { overlay.onPause(); } catch (Throwable t) { Diag.err("overlay pause", t); } }
    public void onActivityStopped(Activity a) { }
    public void onActivitySaveInstanceState(Activity a, Bundle b) { }
    public void onActivityDestroyed(Activity a) { if (isGame(a)) { Diag.log("game activity destroyed"); overlay = null; } }
}
