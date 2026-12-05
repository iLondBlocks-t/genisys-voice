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
                if (m == null) { if (force) toast(a, "Update check: the update file is not valid."); busy = false; return; }
                if (m.versionCode <= currentCode(a)) { if (force) toast(a, "You have the latest version."); busy = false; return; }
                ui.post(new Runnable() { public void run() { prompt(a, m); } });
            } catch (Throwable t) {
                Diag.err("update check", t);
                if (force) toast(a, "Update check failed: " + t.getMessage());
                busy = false;
            }
        }}, "update-check").start();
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
                    if (bad != null) { f.delete(); Diag.toast("Update refused: " + bad); busy = false; return; }
                    install(a, f);
                }});
            } catch (final Throwable t) {
                Diag.err("update download", t);
                ui.post(new Runnable() { public void run() {
                    try { dlg.dismiss(); } catch (Throwable x) { }
                    Diag.toast("Update failed: " + t.getMessage());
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

    private static void install(Activity a, File f) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    Boolean can = (Boolean) PackageManager.class.getMethod("canRequestPackageInstalls").invoke(a.getPackageManager());
                    if (!can.booleanValue()) {
                        Diag.toast("Allow installing from this app, then tap Update again.");
                        Intent s = new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES", Uri.parse("package:" + a.getPackageName()));
                        a.startActivity(s);
                        busy = false;
                        return;
                    }
                } catch (Throwable t) { Diag.err("canRequestPackageInstalls", t); }
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(Uri.fromFile(f), "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.getSharedPreferences("voicechat", 0).edit().putBoolean("relaunch", true).commit();
            a.startActivity(i);
        } catch (Throwable t) {
            Diag.err("install", t);
            Diag.toast("Could not open the installer: " + t);
        }
        busy = false;
    }
}
