package voicechat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.util.Arrays;

/** In-app updater: checks the manifest, shows a one-button prompt, downloads, verifies and opens the Android installer. */
public final class Updater {
    private static final long EVERY_MS = 60L * 60 * 1000;
    private static volatile boolean busy;
    private static final Handler ui = new Handler(Looper.getMainLooper());

    static int currentCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; } catch (Throwable t) { return 0; }
    }

    /** Called when the game window comes to the front. Checks at most once an hour unless forced. */
    public static void maybeCheck(final Activity a, final boolean force) {
        if (busy) return;
        final SharedPreferences p = a.getSharedPreferences("voicechat", 0);
        long now = System.currentTimeMillis();
        if (!force && now - p.getLong("upd_last", 0) < EVERY_MS) return;
        busy = true;
        new Thread(new Runnable() { public void run() {
            try {
                String body = UpdateCore.fetchText(UpdateCore.MANIFEST_URL, false);
                final UpdateCore.Manifest m = UpdateCore.parse(body);
                p.edit().putLong("upd_last", System.currentTimeMillis()).commit();
                if (m == null) { if (force) say(a, "Update check", "The update file is not valid."); busy = false; return; }
                if (m.versionCode <= currentCode(a)) { if (force) say(a, "Update check", "You have the latest version."); busy = false; return; }
                ui.post(new Runnable() { public void run() { prompt(a, m); } });
            } catch (Throwable t) {
                Diag.err("update check", t);
                if (force) say(a, "Update check failed", String.valueOf(t.getMessage()));
                busy = false;
            }
        }}, "update-check").start();
    }


    private static void say(final Activity a, final String title, final String text) {
        ui.post(new Runnable() { public void run() {
            try { new AlertDialog.Builder(a).setTitle(title).setMessage(text).setPositiveButton("OK", null).show(); }
            catch (Throwable t) { Diag.toast(text); }
        }});
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("voicechat", 0); }

    private static void setPending(Context c, File f, int code, boolean launched) {
        prefs(c).edit().putString("pend_path", f.getPath()).putInt("pend_code", code).putBoolean("pend_launched", launched).commit();
    }

    private static void clearPending(Context c) {
        prefs(c).edit().remove("pend_path").remove("pend_code").remove("pend_launched").commit();
    }

    private static boolean canInstall(Activity a) {
        if (Build.VERSION.SDK_INT < 26) return true;
        try { return ((Boolean) PackageManager.class.getMethod("canRequestPackageInstalls").invoke(a.getPackageManager())).booleanValue(); }
        catch (Throwable t) { Diag.err("canRequestPackageInstalls", t); return true; }
    }

    /** Called every time the game window comes to the front. Finishes an update that was waiting (for example for the install permission), else does the normal check. */
    public static void onResume(final Activity a) {
        try {
            if (busy) return;
            SharedPreferences p = prefs(a);
            String path = p.getString("pend_path", null);
            if (path == null) { maybeCheck(a, false); return; }
            int code = p.getInt("pend_code", 0);
            File f = new File(path);
            if (currentCode(a) >= code) { f.delete(); clearPending(a); return; }
            if (p.getBoolean("pend_launched", false)) {
                // We came back from the installer without the update being installed: it was cancelled or failed. Start clean, the prompt shows again.
                f.delete(); clearPending(a); p.edit().putLong("upd_last", 0).commit();
                maybeCheck(a, false);
                return;
            }
            if (!f.isFile()) { clearPending(a); maybeCheck(a, false); return; }
            String bad = checkApk(a, f, null);
            if (bad != null) { f.delete(); clearPending(a); say(a, "Update refused", "The downloaded update was not used: " + bad + ". Press Check for updates to try again."); return; }
            if (!canInstall(a)) {
                busy = true;
                final Activity act = a;
                new AlertDialog.Builder(a).setTitle("Almost done").setCancelable(false)
                    .setMessage("The update is downloaded. Allow installs from this app in the settings page, then come back to the game. The install will start by itself.")
                    .setPositiveButton("Open settings", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { busy = false; openInstallSettings(act); }})
                    .setNegativeButton("Cancel update", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { busy = false; new File(prefs(act).getString("pend_path", "")).delete(); clearPending(act); }})
                    .show();
                return;
            }
            install(a, f, code);
        } catch (Throwable t) { Diag.err("update resume", t); say(a, "Update problem", String.valueOf(t)); busy = false; }
    }

    private static void openInstallSettings(Activity a) {
        try {
            a.startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + a.getPackageName())));
        } catch (Throwable t) {
            Diag.err("open install settings", t);
            say(a, "Update problem", "Could not open the settings page. Open Android Settings, find this app, and allow \"Install unknown apps\", then reopen the game.");
        }
    }

    private static void toast(final Activity a, final String s) { ui.post(new Runnable() { public void run() { Diag.toast(s); } }); }

    private static void prompt(final Activity a, final UpdateCore.Manifest m) {
        try {
            String msg = "New version " + (m.versionName.length() > 0 ? m.versionName : String.valueOf(m.versionCode)) + " is ready."
                + (m.notes.length() > 0 ? "\n\n" + m.notes : "")
                + "\n\nTap Update. It downloads, installs, and the game reopens.";
            new AlertDialog.Builder(a).setTitle("Update available").setMessage(msg).setCancelable(false)
                .setPositiveButton("Update", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { start(a, m); }})
                .setNegativeButton("Later", new DialogInterface.OnClickListener() { public void onClick(DialogInterface d, int w) { busy = false; }})
                .show();
        } catch (Throwable t) { Diag.err("update prompt", t); busy = false; }
    }

    private static void start(final Activity a, final UpdateCore.Manifest m) {
        final AlertDialog dlg = new AlertDialog.Builder(a).setTitle("Updating").setMessage("Downloading 0%").setCancelable(false).create();
        dlg.show();
        new Thread(new Runnable() { public void run() {
            try {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null || !(dir.isDirectory() || dir.mkdirs())) dir = a.getExternalCacheDir();
                if (dir == null) dir = a.getCacheDir();
                final File f = new File(dir, "minecraft-update-" + m.versionCode + ".apk");
                UpdateCore.download(m, f, false, new UpdateCore.Progress() {
                    public void on(final long done, final long total) {
                        final int pc = total > 0 ? (int) (done * 100 / total) : 0;
                        ui.post(new Runnable() { public void run() { dlg.setMessage("Downloading " + pc + "%"); } });
                    }});
                final String bad = checkApk(a, f, m);
                ui.post(new Runnable() { public void run() {
                    try { dlg.dismiss(); } catch (Throwable t) { }
                    if (bad != null) { f.delete(); say(a, "Update refused", bad); busy = false; return; }
                    setPending(a, f, m.versionCode, false);
                    install(a, f, m.versionCode);
                }});
            } catch (final Throwable t) {
                Diag.err("update download", t);
                ui.post(new Runnable() { public void run() {
                    try { dlg.dismiss(); } catch (Throwable x) { }
                    say(a, "Update failed", String.valueOf(t.getMessage()));
                    busy = false;
                }});
            }
        }}, "update-download").start();
    }

    /** Returns null if the file is a newer build of this same app signed with the same key, else the reason. */
    static String checkApk(Context c, File f, UpdateCore.Manifest m) {
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo n = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES);
            if (n == null) return "the file is not a valid app";
            if (!c.getPackageName().equals(n.packageName)) return "wrong app";
            if (n.versionCode <= currentCode(c)) return "not newer";
            PackageInfo me = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
            if (n.signatures == null || me.signatures == null || n.signatures.length == 0) return "no signature";
            for (Signature s : n.signatures) {
                boolean ok = false;
                for (Signature t : me.signatures) if (Arrays.equals(s.toByteArray(), t.toByteArray())) ok = true;
                if (!ok) return "signed with a different key";
            }
            return null;
        } catch (Throwable t) { return "could not check the file (" + t + ")"; }
    }

    private static void install(Activity a, File f, int code) {
        try {
            if (!canInstall(a)) {
                setPending(a, f, code, false);
                busy = false;
                Diag.toast("Allow installs from this app, then come back. The update installs by itself.");
                openInstallSettings(a);
                return;
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            setPending(a, f, code, true);
            prefs(a).edit().putBoolean("relaunch", true).commit();
            a.startActivity(i);
        } catch (Throwable t) {
            Diag.err("install", t);
            clearPending(a);
            say(a, "Could not open the installer", String.valueOf(t));
        }
        busy = false;
    }
}
