package voicechat;

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;
import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;

/** Visible diagnostics: logcat tag "VoiceChat", a log file, and toasts. Never throws. */
public final class Diag {
    private static File file;
    private static Context app;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS");
    private static final Handler UI = new Handler(Looper.getMainLooper());

    private Diag() {}

    public static synchronized void init(Context c) {
        try {
            app = c.getApplicationContext() != null ? c.getApplicationContext() : c;
            File f = null;
            try {
                File sd = Environment.getExternalStorageDirectory();
                if (sd != null && sd.canWrite()) f = new File(sd, "voicechat.log");
            } catch (Throwable t) { }
            if (f == null) {
                try { File d = app.getExternalFilesDir(null); if (d != null) f = new File(d, "voicechat.log"); } catch (Throwable t) { }
            }
            if (f == null) f = new File(app.getFilesDir(), "voicechat.log");
            if (f.exists() && f.length() > 200 * 1024) f.delete();
            file = f;
            log("---- Voice mod started. log file: " + f.getAbsolutePath() + " sdk=" + android.os.Build.VERSION.SDK_INT + " device=" + android.os.Build.MODEL + " pkg=" + app.getPackageName());
        } catch (Throwable t) { Log.e("VoiceChat", "diag init failed", t); }
    }

    public static synchronized void log(String m) {
        try { Log.i("VoiceChat", m); } catch (Throwable t) { }
        try {
            if (file == null) return;
            FileWriter w = new FileWriter(file, true);
            w.write(FMT.format(new Date()) + " " + m + "\n");
            w.close();
        } catch (Throwable t) { }
    }

    public static void err(String m, Throwable e) {
        StringWriter sw = new StringWriter(); e.printStackTrace(new PrintWriter(sw));
        log("ERROR " + m + ": " + sw.toString());
    }

    public static void toast(final String m) {
        log("toast: " + m);
        UI.post(new Runnable() { public void run() { try { if (app != null) Toast.makeText(app, m, Toast.LENGTH_LONG).show(); } catch (Throwable t) { } } });
    }
}
