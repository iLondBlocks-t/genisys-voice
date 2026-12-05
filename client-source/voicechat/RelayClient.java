package voicechat;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** WebSocket (RFC 6455) client for the voice relay. Used when the game-port UDP voice is not connected, and for the list of players.
 *  Rooms are keyed by the game server address. No Android classes, so it runs on a plain JVM for tests. */
public final class RelayClient {
    public static final class Player { public final int id; public final String name; Player(int i, String n) { id = i; name = n; } }
    public interface Listener { void onState(int state, String info); void onRoster(List<Player> list); }

    private final String url, room, name; private final Mixer mixer; private final Listener listener;
    private volatile boolean running; private volatile int state = VoiceClient.OFF; private volatile String info = "";
    private volatile Socket sock; private volatile OutputStream out;
    private final Object wlock = new Object();
    private final SecureRandom rnd = new SecureRandom();
    public volatile int myId = -1; private int seq; private int lastSample;
    private volatile List<Player> roster = new ArrayList<Player>();
    private final Map<Integer, Long> lastHeard = new HashMap<Integer, Long>();
    public volatile long sentFrames, recvFrames, connects;
    public static final int ID_BASE = 100000;   // keeps relay speaker ids apart from UDP ones in the mixer

    public RelayClient(String url, String room, String name, Mixer mixer, Listener l) {
        this.url = url; this.room = room; this.name = name; this.mixer = mixer; this.listener = l;
    }

    public int getState() { return state; }
    public String getInfo() { return info; }
    public List<Player> getRoster() { return roster; }
    public boolean isConnected() { return state == VoiceClient.CONNECTED; }
    /** true if this player sent audio in the last ~500 ms */
    public synchronized boolean isSpeaking(int id) { Long t = lastHeard.get(id); return t != null && System.currentTimeMillis() - t < 500; }

    private void set(int s, String i) {
        if (s == state && i.equals(info)) return;
        state = s; info = i; if (listener != null) { try { listener.onState(s, i); } catch (Throwable t) { } }
    }

    public void start() {
        if (running) return; running = true;
        Thread t = new Thread(new Runnable() { public void run() { loop(); } }, "relay-ws");
        t.setDaemon(true); t.start();
    }

    public void stop() {
        running = false;
        try { Socket s = sock; if (s != null) s.close(); } catch (Exception e) { }
        set(VoiceClient.OFF, "stopped");
    }

    private void loop() {
        int fail = 0;
        while (running) {
            long began = System.currentTimeMillis();
            try {
                set(VoiceClient.CONNECTING, "connecting to relay");
                session();
            } catch (Throwable e) {
                if (running) set(VoiceClient.CONNECTING, "relay: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : " " + e.getMessage()));
            }
            myId = -1; out = null;
            if (!running) break;
            fail = System.currentTimeMillis() - began > 20000 ? 0 : fail + 1;
            try { Thread.sleep(Math.min(15000, 1000L * (1 << Math.min(fail, 4)))); } catch (InterruptedException e) { return; }
        }
    }

    private void session() throws Exception {
        String u = url; boolean tls = true; int port = 443;
        if (u.startsWith("wss://")) u = u.substring(6); else if (u.startsWith("ws://")) { u = u.substring(5); tls = false; port = 80; }
        int sl = u.indexOf('/'); String hostport = sl < 0 ? u : u.substring(0, sl); String path = sl < 0 ? "/" : u.substring(sl);
        String host = hostport; int c = hostport.lastIndexOf(':');
        if (c > 0) { host = hostport.substring(0, c); port = Integer.parseInt(hostport.substring(c + 1)); }
        Socket raw = new Socket(); raw.connect(new InetSocketAddress(host, port), 8000);
        Socket s = raw;
        if (tls) {
            SSLSocket ss = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
            ss.setSoTimeout(8000); ss.startHandshake(); s = ss;
        }
        s.setTcpNoDelay(true); s.setSoTimeout(8000);
        sock = s;
        InputStream in = s.getInputStream(); OutputStream os = s.getOutputStream();
        byte[] kb = new byte[16]; rnd.nextBytes(kb); String key = b64(kb);
        os.write(("GET " + path + " HTTP/1.1\r\nHost: " + host + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: " + key
            + "\r\nSec-WebSocket-Version: 13\r\nUser-Agent: genisys-voice\r\n\r\n").getBytes("UTF-8")); os.flush();
        StringBuilder h = new StringBuilder();
        while (h.indexOf("\r\n\r\n") < 0) { int b = in.read(); if (b < 0) throw new java.io.IOException("closed"); h.append((char) b); if (h.length() > 8192) throw new java.io.IOException("bad reply"); }
        String hs = h.toString();
        if (!hs.startsWith("HTTP/1.1 101")) throw new java.io.IOException("relay says " + hs.substring(0, Math.min(20, hs.indexOf('\r') < 0 ? hs.length() : hs.indexOf('\r'))));
        MessageDigest sha = MessageDigest.getInstance("SHA-1");
        String want = b64(sha.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes("UTF-8")));
        if (hs.indexOf(want) < 0) throw new java.io.IOException("bad handshake");
        out = os; connects++;
        send(1, ("{\"t\":\"join\",\"room\":" + q(room) + ",\"name\":" + q(name) + "}").getBytes("UTF-8"));
        s.setSoTimeout(45000);   // the relay pings every 20 s
        byte[] msg = new byte[0];
        while (running) {
            int b0 = in.read(), b1 = in.read(); if (b0 < 0 || b1 < 0) throw new java.io.IOException("closed");
            int op = b0 & 15; long len = b1 & 127;
            if (len == 126) len = (rd(in) << 8) | rd(in);
            else if (len == 127) { len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | rd(in); }
            if (len > 65536) throw new java.io.IOException("frame too big");
            byte[] p = new byte[(int) len]; int got = 0; while (got < len) { int n = in.read(p, got, (int) len - got); if (n < 0) throw new java.io.IOException("closed"); got += n; }
            if (op == 2) onBinary(p);
            else if (op == 1) onText(new String(p, "UTF-8"));
            else if (op == 9) send(10, p);
            else if (op == 8) throw new java.io.IOException("relay closed");
        }
    }

    private static int rd(InputStream in) throws java.io.IOException { int b = in.read(); if (b < 0) throw new java.io.IOException("closed"); return b; }

    private void onBinary(byte[] p) {
        if (p.length != 5 + Adpcm.FRAME_BYTES || (p[0] & 0xff) != 0x82) return;
        int id = ((p[1] & 0xff) << 8) | (p[2] & 0xff), sq = ((p[3] & 0xff) << 8) | (p[4] & 0xff);
        recvFrames++;
        synchronized (this) { lastHeard.put(id, System.currentTimeMillis()); }
        mixer.push(ID_BASE + id, sq, p, 5, Adpcm.FRAME_BYTES);
    }

    private void onText(String t) {
        try {
            if (t.contains("\"ack\"")) { myId = intAfter(t, "\"id\":"); set(VoiceClient.CONNECTED, "connected (relay)"); }
            else if (t.contains("\"roster\"")) {
                List<Player> l = new ArrayList<Player>();
                int i = 0;
                while ((i = t.indexOf("{\"id\":", i)) >= 0) {
                    int id = intAfter(t, "\"id\":", i);
                    int n = t.indexOf("\"name\":\"", i); if (n < 0) break; n += 8;
                    StringBuilder b = new StringBuilder(); int j = n;
                    while (j < t.length() && t.charAt(j) != '"') {
                        char ch = t.charAt(j);
                        if (ch == '\\' && j + 1 < t.length()) {
                            char e = t.charAt(++j);
                            if (e == 'u' && j + 4 < t.length()) { b.append((char) Integer.parseInt(t.substring(j + 1, j + 5), 16)); j += 4; } else b.append(e == 'n' ? ' ' : e);
                        } else b.append(ch);
                        j++;
                    }
                    l.add(new Player(id, b.toString())); i = j;
                }
                roster = l; if (listener != null) listener.onRoster(l);
            } else if (t.contains("\"err\"")) set(VoiceClient.ERROR, "relay: " + t);
        } catch (Throwable e) { }
    }

    private static int intAfter(String t, String k) { return intAfter(t, k, 0); }
    private static int intAfter(String t, String k, int from) {
        int i = t.indexOf(k, from) + k.length(), j = i; while (j < t.length() && Character.isDigit(t.charAt(j))) j++;
        return Integer.parseInt(t.substring(i, j));
    }

    private static String q(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (c == '"' || c == '\\') b.append('\\').append(c); else if (c < 32) b.append(' '); else b.append(c); }
        return b.append('"').toString();
    }

    private static String b64(byte[] d) {
        final String A = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < d.length; i += 3) {
            int v = (d[i] & 0xff) << 16 | (i + 1 < d.length ? (d[i + 1] & 0xff) << 8 : 0) | (i + 2 < d.length ? (d[i + 2] & 0xff) : 0);
            b.append(A.charAt(v >> 18 & 63)).append(A.charAt(v >> 12 & 63));
            b.append(i + 1 < d.length ? A.charAt(v >> 6 & 63) : '=').append(i + 2 < d.length ? A.charAt(v & 63) : '=');
        }
        return b.toString();
    }

    private void send(int op, byte[] p) {
        OutputStream o = out; if (o == null) return;
        byte[] m = new byte[4]; rnd.nextBytes(m);
        int hl = p.length < 126 ? 2 : 4;
        byte[] f = new byte[hl + 4 + p.length];
        f[0] = (byte) (0x80 | op);
        if (p.length < 126) f[1] = (byte) (0x80 | p.length); else { f[1] = (byte) (0x80 | 126); f[2] = (byte) (p.length >> 8); f[3] = (byte) p.length; }
        System.arraycopy(m, 0, f, hl, 4);
        for (int i = 0; i < p.length; i++) f[hl + 4 + i] = (byte) (p[i] ^ m[i & 3]);
        try { synchronized (wlock) { o.write(f); o.flush(); } } catch (Exception e) { try { Socket s = sock; if (s != null) s.close(); } catch (Exception x) { } }
    }

    /** Send one 20 ms frame. Only while connected to the relay. */
    public boolean sendFrame(short[] pcm, int off) {
        if (!running || state != VoiceClient.CONNECTED) return false;
        byte[] enc = Adpcm.encode(pcm, off, lastSample);
        lastSample = pcm[off + Adpcm.FRAME_SAMPLES - 1];
        byte[] b = new byte[3 + enc.length];
        b[0] = 2; int s = seq++ & 0xffff; b[1] = (byte) (s >> 8); b[2] = (byte) s;
        System.arraycopy(enc, 0, b, 3, enc.length);
        send(2, b); sentFrames++; return true;
    }
}
