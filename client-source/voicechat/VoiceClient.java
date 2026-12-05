package voicechat;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;

/** UDP connection to the VoiceChat relay plugin. No Android classes, so it runs on a plain JVM for tests.
 *  Handshake: HELLO is repeated with backoff until the server ACKs. After that a HELLO every few seconds keeps NAT mappings
 *  alive. If the server goes silent the client opens a fresh socket (new source port) and starts over. */
public final class VoiceClient {
    public interface Listener { void onState(int state, String info); }
    public static final int OFF = 0, CONNECTING = 1, CONNECTED = 2, ERROR = 3;

    private final String host; private final int port; private final String token;
    private final Mixer mixer; private final Listener listener;
    private volatile boolean running; private volatile int state = OFF; private volatile String lastInfo = "";
    private volatile DatagramSocket sock; private volatile InetSocketAddress server;
    private final Object wake = new Object(); private volatile boolean helloNow;
    private int seq; private int lastSample;
    public volatile int clientId = -1; public volatile boolean proximity; public volatile int radius = 40;
    public volatile long sentFrames, recvFrames, helloSent, socketsOpened;
    private volatile long lastRx;
    /** tunables (tests shorten them) */
    public volatile int noReplyAfterMs = 6000, silentAfterMs = 12000, keepAliveMs = 4000;

    public VoiceClient(String host, int port, String token, Mixer mixer, Listener l) {
        this.host = host; this.port = port; this.token = Addr.code(token); this.mixer = mixer; this.listener = l;
    }

    public int getState() { return state; }
    public String getInfo() { return lastInfo; }

    private void set(int s, String info) {
        if (s == state && info.equals(lastInfo)) return;
        state = s; lastInfo = info; if (listener != null) { try { listener.onState(s, info); } catch (Throwable t) { } }
    }

    public void start() {
        if (running) return;
        running = true; set(CONNECTING, "connecting to " + host + ":" + port);
        Thread ka = new Thread(new Runnable() { public void run() { loop(); } }, "voice-ka");
        ka.setDaemon(true); ka.start();
        Thread rx = new Thread(new Runnable() { public void run() { receive(); } }, "voice-rx");
        rx.setDaemon(true); rx.start();
    }

    public void stop() {
        if (!running) return;
        running = false;
        try { DatagramSocket s = sock; if (s != null && server != null) { byte[] b = Proto.wrap(new byte[]{Proto.C_BYE}); s.send(new DatagramPacket(b, b.length, server)); } } catch (Exception e) { }
        DatagramSocket s = sock; if (s != null) s.close();
        synchronized (wake) { wake.notifyAll(); }
        set(OFF, "stopped");
    }

    private boolean openSocket() {
        try {
            DatagramSocket old = sock; if (old != null) old.close();
            DatagramSocket s = new DatagramSocket(); s.setSoTimeout(1000);
            sock = s; socketsOpened++; return true;
        } catch (Exception e) { set(ERROR, "cannot open network: " + e.getMessage()); return false; }
    }

    private boolean resolve() {
        try { server = new InetSocketAddress(InetAddress.getByName(host), port); return true; }
        catch (Exception e) { set(ERROR, "cannot find server address \"" + host + "\" (check spelling / internet)"); return false; }
    }

    private void loop() {
        long begin = System.currentTimeMillis(); int attempt = 0; long lastReset = begin;
        while (running) {
            if (server == null && !resolve()) { sleep(3000); continue; }
            if (sock == null && !openSocket()) { sleep(3000); continue; }
            try {
                byte[] h = Proto.wrap(Proto.hello(token));
                sock.send(new DatagramPacket(h, h.length, server)); helloSent++;
            } catch (Exception e) {
                if (running) set(ERROR, "no network: " + e.getMessage());
            }
            long now = System.currentTimeMillis();
            long wait;
            if (state == CONNECTED) {
                wait = keepAliveMs; attempt = 0;
                if (now - lastRx > silentAfterMs) {
                    // server silent: assume the network changed. new socket = new source port.
                    set(CONNECTING, "connection lost, reconnecting"); openSocket(); begin = now; attempt = 0;
                }
            } else {
                attempt++;
                wait = Math.min(4000, 500L * attempt); // 0.5 s, 1 s, 1.5 s ... 4 s
                if (state == CONNECTING && now - begin > noReplyAfterMs && server != null) {
                    set(CONNECTING, "no reply from server: check the address and port " + port + ", and that the server has the voice-enabled server file and the VoiceChat plugin");
                    if (now - lastReset > 3 * noReplyAfterMs) { openSocket(); lastReset = now; }
                }
            }
            synchronized (wake) {
                if (!helloNow) { try { wake.wait(wait); } catch (InterruptedException e) { return; } }
                helloNow = false;
            }
        }
    }

    private void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { } }

    private void receive() {
        byte[] buf = new byte[1500];
        while (running) {
            DatagramSocket s = sock;
            if (s == null) { sleep(50); continue; }
            try {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                s.receive(p);
                // every datagram carries the voice magic byte first, so the game server can tell it from game traffic
                if (p.getLength() < 2 || buf[0] != Proto.MAGIC_BYTE) continue;
                System.arraycopy(buf, 1, buf, 0, p.getLength() - 1);
                final int plen = p.getLength() - 1;
                if (server != null && p.getPort() != port) continue;   // only the relay's own port
                lastRx = System.currentTimeMillis();
                int t = buf[0] & 0xff;
                if (t == Proto.S_ACK && plen >= 4) {
                    clientId = ((buf[1] & 0xff) << 8) | (buf[2] & 0xff); proximity = (buf[3] & 1) != 0;
                    if (plen >= 5 && (buf[4] & 0xff) > 0) { radius = buf[4] & 0xff; mixer.setRadius(proximity ? radius : 0); }
                    set(CONNECTED, "connected");
                } else if (t == Proto.S_AUDIO && plen == 5 + Adpcm.FRAME_BYTES) {
                    int sid = ((buf[1] & 0xff) << 8) | (buf[2] & 0xff);
                    int sq = ((buf[3] & 0xff) << 8) | (buf[4] & 0xff);
                    recvFrames++;
                    mixer.push(sid, sq, buf, 5, Adpcm.FRAME_BYTES);
                } else if (t == Proto.S_AUDIO3 && plen == 7 + Adpcm.FRAME_BYTES) {
                    int sid = ((buf[1] & 0xff) << 8) | (buf[2] & 0xff);
                    int sq = ((buf[3] & 0xff) << 8) | (buf[4] & 0xff);
                    recvFrames++;
                    mixer.push(sid, sq, buf, 7, Adpcm.FRAME_BYTES, buf[5] & 0xff, buf[6]);
                } else if (t == Proto.S_ERR && plen >= 2) {
                    int code = buf[1];
                    if (code == 5) { synchronized (wake) { helloNow = true; wake.notifyAll(); } if (state == CONNECTED) set(CONNECTING, "re-registering"); }
                    else set(ERROR, code == 1 ? "wrong code: type /voice in game and enter the new code"
                        : code == 2 ? "join the game server first, then connect"
                        : code == 3 ? "muted by an admin" : "slow down");
                }
            } catch (SocketTimeoutException e) {
                // loop to pick up a replaced socket
            } catch (Exception e) {
                if (running) sleep(50);
            }
        }
    }

    /** Send one 20 ms frame (Adpcm.FRAME_SAMPLES samples). Only works while CONNECTED. */
    public boolean sendFrame(short[] pcm, int off) {
        DatagramSocket s = sock;
        if (!running || state != CONNECTED || s == null) return false;
        try {
            byte[] enc = Adpcm.encode(pcm, off, lastSample);
            lastSample = pcm[off + Adpcm.FRAME_SAMPLES - 1];
            byte[] b = Proto.wrap(Proto.audio(seq++ & 0xffff, enc));
            s.send(new DatagramPacket(b, b.length, server));
            sentFrames++;
            return true;
        } catch (Exception e) { return false; }
    }
}
