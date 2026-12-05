package voicechat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.PixelFormat;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** Floating microphone button drawn over the game, plus the settings dialog. Holds the whole voice session for one activity. */
public final class VoiceOverlay extends View {
    private static final int ASK = 7731;
    private final Activity act;
    private final Mixer mixer = new Mixer();
    private final Audio audio = new Audio(mixer);
    static final String DEF_HOST = "144.217.64.5";
    static final int DEF_PORT = 6837;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private VoiceClient client;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private boolean down, longFired, started;
    private float downX, downY;
    private volatile int state = VoiceClient.OFF;
    private volatile String info = "";
    private volatile String lastToast = "";
    private boolean micToasted;
    private final Runnable longPress = new Runnable() { public void run() { longFired = true; showSettings(); } };
    private final Runnable tick = new Runnable() {
        public void run() {
            invalidate();
            if (client != null && audio.micFailed() && !micToasted) {
                micToasted = true;
                Diag.toast("Microphone blocked. Android settings > Apps > Minecraft > Permissions > Microphone: allow.");
            }
            if (started) ui.postDelayed(this, 80);
        }
    };

    public VoiceOverlay(Activity a) {
        super(a);
        act = a; dp = a.getResources().getDisplayMetrics().density;
        prefs = a.getSharedPreferences("voicechat", Context.MODE_PRIVATE);
        mixer.setGain(prefs.getInt("vol", 100) / 100f);
        audio.setOpenMic(prefs.getBoolean("open", true));
    }

    private boolean shown;
    private int tries;
    /** NativeActivity gives its window surface to native code, so ordinary views in that window are never drawn.
     *  The button therefore lives in its own sub-window (own surface, own touch handling) on top of the game. */
    public void show() {
        if (shown) return;
        try {
            final View decor = act.getWindow().getDecorView();
            if (decor.getWindowToken() == null) {
                if (++tries > 40) { Diag.log("gave up: game window has no token"); Diag.toast("Voice mod: cannot attach button"); return; }
                Diag.log("game window not ready, retry " + tries);
                ui.postDelayed(new Runnable() { public void run() { show(); } }, 250);
                return;
            }
            int sz = (int) (58 * dp);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(sz, sz, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.RIGHT;
            lp.x = (int) (10 * dp); lp.y = (int) (prefs.getInt("topdp", 96) * dp);
            lp.token = decor.getWindowToken();
            lp.setTitle("VoiceChatButton");
            act.getWindowManager().addView(this, lp);
            shown = true;
            Diag.log("button window added (token ok, size " + sz + "px)");
            if (!prefs.getBoolean("shownOnce", false)) { prefs.edit().putBoolean("shownOnce", true).commit(); }
            Diag.toast("Voice mod ready: mic button at top right");
        } catch (Throwable t) {
            Diag.err("show button", t);
            Diag.toast("Voice mod error: " + t);
        }
    }

    public void hide() {
        if (!shown) return;
        try { act.getWindowManager().removeViewImmediate(this); } catch (Throwable t) { Diag.err("hide button", t); }
        shown = false; tries = 0;
    }

    public void onResume() {
        started = true; ui.post(tick); show();
        if (prefs.getString("code", "").length() > 0 && prefs.getString("host", DEF_HOST).length() > 0 && prefs.getBoolean("auto", true)) connect();
    }

    public void onPause() {
        started = false; disconnect(); hide();
    }

    // ---- session ----
    private void connect() {
        disconnect();
        Addr ad = Addr.parse(prefs.getString("host", DEF_HOST), String.valueOf(prefs.getInt("port", DEF_PORT)), DEF_PORT);
        String code = Addr.code(prefs.getString("code", ""));
        if (ad.host.length() == 0 || code.length() == 0) { Diag.toast("Enter the server address and your code (type /voice in game)"); showSettings(); return; }
        micToasted = false; lastToast = "";
        Diag.toast("Voice: connecting to " + ad.host + ":" + ad.port + " ...");
        client = new VoiceClient(ad.host, ad.port, code, mixer, new VoiceClient.Listener() {
            public void onState(int s, String i) {
                state = s; info = i; Diag.log("voice state " + s + ": " + i);
                String msg = null;
                if (s == VoiceClient.CONNECTED) msg = "Voice chat connected. Hold the mic button to talk.";
                else if (s == VoiceClient.ERROR) msg = "Voice: " + i;
                else if (s == VoiceClient.CONNECTING && (i.startsWith("no reply") || i.startsWith("connection lost"))) msg = "Voice: " + i;
                if (msg != null && !msg.equals(lastToast)) { lastToast = msg; Diag.toast(msg); }
                if (s == VoiceClient.CONNECTING && i.startsWith("connecting")) lastToast = "";
            }
        });
        audio.setClient(client);
        client.start();
        boolean perm = hasMicPermission();
        Diag.log("connect " + ad.host + ":" + ad.port + " mic permission=" + perm);
        if (perm) audio.start(); else askPermission();
    }

    private void disconnect() {
        audio.stop(); audio.setClient(null);
        if (client != null) { client.stop(); client = null; }
        state = VoiceClient.OFF;
    }

    private boolean hasMicPermission() {
        if (android.os.Build.VERSION.SDK_INT < 23) return true;
        try {
            Object r = Activity.class.getMethod("checkSelfPermission", String.class).invoke(act, "android.permission.RECORD_AUDIO");
            return ((Integer) r).intValue() == 0;
        } catch (Throwable t) { return true; }
    }

    private void askPermission() {
        try {
            Activity.class.getMethod("requestPermissions", String[].class, int.class)
                    .invoke(act, new Object[]{new String[]{"android.permission.RECORD_AUDIO"}, Integer.valueOf(ASK)});
        } catch (Throwable t) { }
        // MainActivity has no result callback we can hook, so poll until the user answers (max 90 s)
        final int[] n = {0};
        ui.postDelayed(new Runnable() {
            public void run() {
                if (client == null) return;
                if (hasMicPermission()) { audio.start(); return; }
                if (++n[0] < 180) ui.postDelayed(this, 500);
                else Diag.toast("Microphone permission was not granted, so others cannot hear you.");
            }
        }, 500);
    }

    // ---- button ----
    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                down = true; longFired = false; downX = e.getRawX(); downY = e.getRawY();
                ui.postDelayed(longPress, 650);
                if (!prefs.getBoolean("open", true)) audio.setTalking(true);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(e.getRawX() - downX) > 20 * dp || Math.abs(e.getRawY() - downY) > 20 * dp) ui.removeCallbacks(longPress);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                down = false; ui.removeCallbacks(longPress); audio.setTalking(false);
                if (!longFired && e.getActionMasked() == MotionEvent.ACTION_UP) tapped();
                invalidate();
                return true;
        }
        return true;
    }

    private void tapped() {
        if (client == null || state == VoiceClient.OFF) { connect(); return; }
        if (state == VoiceClient.ERROR) { toast(info); connect(); return; }
        if (audio.micFailed()) { toast("Microphone not available. Allow it in Android settings."); return; }
        if (prefs.getBoolean("open", true)) {
            audio.setMuted(!audio.isMuted());
            toast(audio.isMuted() ? "Mic muted" : "Mic on");
        }
    }

    private void toast(String m) { Toast.makeText(act, m, Toast.LENGTH_SHORT).show(); }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2, r = Math.min(w, h) / 2 - 2 * dp;
        boolean open = prefs.getBoolean("open", true);
        boolean sending = audio.isSending() && state == VoiceClient.CONNECTED;
        int ring;
        if (state == VoiceClient.CONNECTED) ring = sending ? 0xFFE53935 : 0xFF43A047;
        else if (state == VoiceClient.CONNECTING) ring = 0xFFFFB300;
        else if (state == VoiceClient.ERROR) ring = 0xFFE53935;
        else ring = 0xFF9E9E9E;
        p.setStyle(Paint.Style.FILL); p.setColor(down || sending ? 0xDD3A1010 : 0xCC202020);
        c.drawCircle(cx, cy, r, p);
        // level ring: grows with mic loudness while sending
        float lv = sending ? Math.min(1f, audio.getLevel() / 12000f) : 0f;
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(3 * dp + 3 * dp * lv); p.setColor(ring);
        c.drawCircle(cx, cy, r - 2 * dp, p);
        // microphone glyph
        int ink = (open && audio.isMuted()) ? 0xFF9E9E9E : 0xFFFFFFFF;
        p.setColor(ink); p.setStyle(Paint.Style.FILL);
        float bw = r * 0.34f, bh = r * 0.62f;
        RectF body = new RectF(cx - bw / 2, cy - r * 0.50f, cx + bw / 2, cy - r * 0.50f + bh);
        c.drawRoundRect(body, bw / 2, bw / 2, p);
        p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.2f * dp); p.setStrokeCap(Paint.Cap.ROUND);
        RectF arc = new RectF(cx - r * 0.38f, cy - r * 0.34f, cx + r * 0.38f, cy + r * 0.34f);
        Path pa = new Path(); pa.addArc(arc, 0, 180); c.drawPath(pa, p);
        c.drawLine(cx, cy + r * 0.34f, cx, cy + r * 0.56f, p);
        c.drawLine(cx - r * 0.20f, cy + r * 0.56f, cx + r * 0.20f, cy + r * 0.56f, p);
        if (open && audio.isMuted() || state == VoiceClient.OFF) {
            p.setColor(0xFFE53935); p.setStrokeWidth(3 * dp);
            c.drawLine(cx - r * 0.55f, cy - r * 0.55f, cx + r * 0.55f, cy + r * 0.55f, p);
        }
    }

    // ---- settings ----
    private void showSettings() {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp); box.setPadding(pad, pad, pad, pad);
        TextView t = new TextView(act);
        t.setText("Voice chat\nIn the game type /voice to get your code. Voice uses the same address and port as the game server.");
        box.addView(t);
        final EditText host = field(box, "Server address (same as the game server)", prefs.getString("host", DEF_HOST), false);
        final EditText port = field(box, "Server port (the game port)", String.valueOf(prefs.getInt("port", DEF_PORT)), true);
        final EditText code = field(box, "Your code", prefs.getString("code", ""), false);
        final CheckBox open = new CheckBox(act); open.setText("Open mic: transmits when you speak (tap the button to mute). Off = hold the button to talk.");
        open.setChecked(prefs.getBoolean("open", true)); box.addView(open);
        TextView vl = new TextView(act); vl.setText("Volume"); box.addView(vl);
        final SeekBar vol = new SeekBar(act); vol.setMax(200); vol.setProgress(prefs.getInt("vol", 100)); box.addView(vol);
        TextView st = new TextView(act);
        st.setText("Status: " + (state == VoiceClient.CONNECTED ? "connected" : state == VoiceClient.CONNECTING ? "connecting" : state == VoiceClient.ERROR ? info : "off"));
        box.addView(st);
        android.widget.ScrollView sv = new android.widget.ScrollView(act); sv.addView(box);
        new AlertDialog.Builder(act).setTitle("Voice chat").setView(sv)
            .setPositiveButton("Save and connect", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    Addr ad = Addr.parse(host.getText().toString(), port.getText().toString(), DEF_PORT);
                    prefs.edit().putString("host", ad.host).putInt("port", ad.port)
                        .putString("code", Addr.code(code.getText().toString())).putBoolean("open", open.isChecked())
                        .putInt("vol", vol.getProgress()).putBoolean("auto", true).commit();
                    mixer.setGain(vol.getProgress() / 100f); audio.setOpenMic(open.isChecked()); audio.setMuted(false);
                    connect();
                }})
            .setNeutralButton("Check for updates", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { Updater.maybeCheck(act, true); }})
            .setNegativeButton("Disconnect", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { prefs.edit().putBoolean("auto", false).commit(); disconnect(); }})
            .show();
    }

    private EditText field(LinearLayout box, String label, String val, boolean num) {
        TextView l = new TextView(act); l.setText(label); box.addView(l);
        EditText e = new EditText(act); e.setSingleLine(true); e.setText(val);
        if (num) e.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }
}
