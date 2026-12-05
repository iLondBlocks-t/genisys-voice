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
    private RelayClient relay;
    private volatile boolean active;
    private volatile boolean relayUp;
    private boolean relayToasted;
    private RosterView rosterView; private boolean rosterShown; private int rosterRows = -1;
    static final String DEF_RELAY = "wss://voice-relay-p77w4vwj76j5269g4-8080.app.github.dev/ws";
    static final String RELAY_JSON = "https://raw.githubusercontent.com/iLondBlocks-t/genisys-voice/main/relay.json";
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
            invalidate(); updateRoster();
            if (active && audio.micFailed() && !micToasted) {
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
        if (prefs.getString("host", DEF_HOST).length() > 0 && prefs.getBoolean("auto", true)) connect();
    }

    public void onPause() {
        started = false; disconnect(); hide(); hideRoster();
    }

    // ---- session ----
    private int effState() {
        if (state == VoiceClient.CONNECTED) return state;
        if (relayUp) return VoiceClient.CONNECTED;
        return state;
    }

    private String myName() {
        String n = prefs.getString("name", "").trim();
        if (n.length() == 0) {
            try {
                java.io.File f = new java.io.File(android.os.Environment.getExternalStorageDirectory(), "games/com.mojang/minecraftpe/options.txt");
                java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
                try { String l; while ((l = r.readLine()) != null) if (l.startsWith("mp_username:")) { n = l.substring(12).trim(); break; } } finally { r.close(); }
            } catch (Throwable t) { Diag.log("options.txt name: " + t); }
        }
        if (n.length() == 0) {
            n = prefs.getString("autoname", "");
            if (n.length() == 0) { n = "Player" + (1000 + new java.util.Random().nextInt(9000)); prefs.edit().putString("autoname", n).commit(); }
        }
        return n.length() > 24 ? n.substring(0, 24) : n;
    }

    private void startRelay(final Addr ad) {
        final String name = myName();
        final String room = ad.host + ":" + ad.port;
        final RelayClient[] holder = new RelayClient[1];
        final String cached = prefs.getString("relayUrl", DEF_RELAY);
        relayToasted = false;
        // find the current relay address (the repo file can change when the temporary Codespace is replaced), then connect
        new Thread(new Runnable() { public void run() {
            String url = cached;
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(RELAY_JSON + "?t=" + System.currentTimeMillis()).openConnection();
                c.setConnectTimeout(6000); c.setReadTimeout(6000);
                java.io.InputStream in = c.getInputStream(); java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(); byte[] b = new byte[1024]; int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                String s = bo.toString("UTF-8"); int i = s.indexOf("\"url\""); 
                if (i >= 0) { int q1 = s.indexOf('"', s.indexOf(':', i) + 1), q2 = s.indexOf('"', q1 + 1); if (q1 > 0 && q2 > q1) { String u = s.substring(q1 + 1, q2); if (u.startsWith("wss://")) { url = u; prefs.edit().putString("relayUrl", u).commit(); } } }
            } catch (Throwable t) { Diag.log("relay.json: " + t); }
            final String fu = url;
            ui.post(new Runnable() { public void run() {
                if (!active) return;
                relay = new RelayClient(fu, room, name, mixer, new RelayClient.Listener() {
                    public void onState(int s, String i) {
                        relayUp = s == VoiceClient.CONNECTED; Diag.log("relay state " + s + ": " + i);
                        if (relayUp && !relayToasted) { relayToasted = true; Diag.toast("Voice connected as " + name + " (room " + room + ")"); }
                    }
                    public void onRoster(java.util.List<RelayClient.Player> l) { }
                });
                audio.setRelay(relay); relay.start();
            }});
        }}, "relay-find").start();
    }

    private void connect() {
        disconnect();
        Addr ad = Addr.parse(prefs.getString("host", DEF_HOST), String.valueOf(prefs.getInt("port", DEF_PORT)), DEF_PORT);
        String code = Addr.code(prefs.getString("code", ""));
        if (ad.host.length() == 0) { Diag.toast("Enter the game server address"); showSettings(); return; }
        micToasted = false; lastToast = ""; active = true;
        if (code.length() > 0) {
            Diag.toast("Voice: connecting to " + ad.host + ":" + ad.port + " ...");
            client = new VoiceClient(ad.host, ad.port, code, mixer, new VoiceClient.Listener() {
                public void onState(int s, String i) {
                    state = s; info = i; Diag.log("voice state " + s + ": " + i);
                    String msg = null;
                    if (s == VoiceClient.CONNECTED) msg = "Voice chat connected. Hold the mic button to talk.";
                    else if (s == VoiceClient.ERROR) msg = "Voice: " + i;
                    if (msg != null && !msg.equals(lastToast)) { lastToast = msg; Diag.toast(msg); }
                    if (s == VoiceClient.CONNECTING && i.startsWith("connecting")) lastToast = "";
                }
            });
            audio.setClient(client);
            client.start();
        }
        startRelay(ad);
        boolean perm = hasMicPermission();
        Diag.log("connect " + ad.host + ":" + ad.port + " udp=" + (code.length() > 0) + " mic permission=" + perm);
        if (perm) audio.start(); else askPermission();
    }

    private void disconnect() {
        active = false; relayUp = false;
        audio.stop(); audio.setClient(null); audio.setRelay(null);
        if (client != null) { client.stop(); client = null; }
        if (relay != null) { relay.stop(); relay = null; }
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
                if (!active) return;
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
        if (!active) { connect(); return; }
        if (effState() == VoiceClient.ERROR) { toast(info); connect(); return; }
        if (effState() == VoiceClient.CONNECTING) { toast("Connecting..."); return; }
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
        int st = effState();
        boolean sending = audio.isSending() && st == VoiceClient.CONNECTED;
        int ring;
        if (st == VoiceClient.CONNECTED) ring = sending ? 0xFFE53935 : 0xFF43A047;
        else if (st == VoiceClient.CONNECTING) ring = 0xFFFFB300;
        else if (st == VoiceClient.ERROR) ring = 0xFFE53935;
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
        if (open && audio.isMuted() || st == VoiceClient.OFF) {
            p.setColor(0xFFE53935); p.setStrokeWidth(3 * dp);
            c.drawLine(cx - r * 0.55f, cy - r * 0.55f, cx + r * 0.55f, cy + r * 0.55f, p);
        }
    }


    // ---- player list window ----
    private final class RosterView extends View {
        java.util.List<RelayClient.Player> list = new java.util.ArrayList<RelayClient.Player>(); int me = -1;
        RosterView(Activity a) { super(a); }
        @Override protected void onDraw(Canvas c) {
            float row = 20 * dp; Paint q = p; int y = 0;
            for (RelayClient.Player pl : list) {
                boolean talk = relay != null && relay.isSpeaking(pl.id);
                q.setStyle(Paint.Style.FILL); q.setColor(0xAA101010);
                c.drawRoundRect(new RectF(0, y * row + 1, getWidth(), (y + 1) * row - 1), 5 * dp, 5 * dp, q);
                q.setColor(talk ? 0xFF43A047 : 0xFF757575); c.drawCircle(9 * dp, y * row + row / 2, 4 * dp, q);
                q.setColor(0xFFFFFFFF); q.setTextSize(12 * dp); q.setStyle(Paint.Style.FILL);
                String n = pl.name; if (n.length() > 16) n = n.substring(0, 15) + "..";
                c.drawText(n, 18 * dp, y * row + row / 2 + 4 * dp, q);
                y++;
            }
        }
    }

    private void updateRoster() {
        try {
            RelayClient r = relay;
            java.util.List<RelayClient.Player> l = new java.util.ArrayList<RelayClient.Player>();
            if (r != null && relayUp) for (RelayClient.Player pl : r.getRoster()) if (pl.id != r.myId) l.add(pl);
            if (l.size() > 8) l = l.subList(0, 8);
            if (l.isEmpty() || !shown) { hideRoster(); return; }
            final View decor = act.getWindow().getDecorView(); if (decor.getWindowToken() == null) return;
            if (rosterView == null) rosterView = new RosterView(act);
            rosterView.list = l; rosterView.me = r.myId;
            int h = (int) (l.size() * 20 * dp), w = (int) (130 * dp);
            if (!rosterShown) {
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
                lp.gravity = Gravity.TOP | Gravity.RIGHT; lp.x = (int) (10 * dp); lp.y = (int) ((prefs.getInt("topdp", 96) + 62) * dp);
                lp.token = decor.getWindowToken(); lp.setTitle("VoiceChatRoster");
                act.getWindowManager().addView(rosterView, lp); rosterShown = true; rosterRows = l.size();
            } else if (rosterRows != l.size()) {
                WindowManager.LayoutParams lp = (WindowManager.LayoutParams) rosterView.getLayoutParams(); lp.height = h; lp.width = w;
                act.getWindowManager().updateViewLayout(rosterView, lp); rosterRows = l.size();
            }
            rosterView.invalidate();
        } catch (Throwable t) { Diag.err("roster", t); }
    }

    private void hideRoster() {
        if (!rosterShown) return;
        try { act.getWindowManager().removeViewImmediate(rosterView); } catch (Throwable t) { }
        rosterShown = false; rosterRows = -1;
    }

    // ---- settings ----
    private void showSettings() {
        LinearLayout box = new LinearLayout(act);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * dp); box.setPadding(pad, pad, pad, pad);
        TextView t = new TextView(act);
        t.setText("Voice chat\nEnter the address of the game server you play on. Everyone on the same address hears each other and sees each other's name. The code (type /voice in game) is optional: it only adds distance-based voice on the Genisys server.");
        box.addView(t);
        final EditText host = field(box, "Server address (same as the game server)", prefs.getString("host", DEF_HOST), false);
        final EditText port = field(box, "Server port (the game port)", String.valueOf(prefs.getInt("port", DEF_PORT)), true);
        final EditText code = field(box, "Your code (optional)", prefs.getString("code", ""), false);
        final EditText nm = field(box, "Your name (empty = your in-game name)", prefs.getString("name", ""), false);
        final CheckBox open = new CheckBox(act); open.setText("Open mic: transmits when you speak (tap the button to mute). Off = hold the button to talk.");
        open.setChecked(prefs.getBoolean("open", true)); box.addView(open);
        TextView vl = new TextView(act); vl.setText("Volume"); box.addView(vl);
        final SeekBar vol = new SeekBar(act); vol.setMax(200); vol.setProgress(prefs.getInt("vol", 100)); box.addView(vol);
        TextView st = new TextView(act);
        int es = effState(); st.setText("Status: " + (es == VoiceClient.CONNECTED ? "connected" + (relayUp ? " (relay" + (relay != null ? ", " + relay.getRoster().size() + " online" : "") + ")" : "") : es == VoiceClient.CONNECTING ? "connecting" : es == VoiceClient.ERROR ? info : "off"));
        box.addView(st);
        android.widget.ScrollView sv = new android.widget.ScrollView(act); sv.addView(box);
        new AlertDialog.Builder(act).setTitle("Voice chat").setView(sv)
            .setPositiveButton("Save and connect", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    Addr ad = Addr.parse(host.getText().toString(), port.getText().toString(), DEF_PORT);
                    prefs.edit().putString("host", ad.host).putInt("port", ad.port)
                        .putString("code", Addr.code(code.getText().toString())).putString("name", nm.getText().toString().trim()).putBoolean("open", open.isChecked())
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
