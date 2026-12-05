package voicechat;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After an update installs over the game, open the game again (Android 9 and older allow this from the background). */
public class RelaunchReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent in) {
        try {
            if (!c.getSharedPreferences("voicechat", 0).getBoolean("relaunch", false)) return;
            c.getSharedPreferences("voicechat", 0).edit().putBoolean("relaunch", false).commit();
            Intent l = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
            if (l != null) { l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(l); }
        } catch (Throwable t) { }
    }
}
