package voicechat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/** Per-speaker jitter buffers and a mixer. Thread safe. One mix() call produces one 20 ms frame. */
public final class Mixer {
    public static final int PREBUFFER = 3;   // frames held before a talker starts playing (60 ms)
    public static final int MAX_QUEUE = 10;  // frames kept per talker, older ones are dropped
    private static final int IDLE_FRAMES = 50; // 1 s without audio: forget the talker

    private static final class Frame {
        final short[] pcm; final float l, r;
        Frame(short[] p, float l, float r) { pcm = p; this.l = l; this.r = r; }
    }
    private static final class Stream {
        final ArrayList<Frame> q = new ArrayList<Frame>();
        boolean playing; int lastSeq = -1; int idle; float curL = -1, curR = -1;
    }

    private final Map<Integer, Stream> streams = new HashMap<Integer, Stream>();
    private volatile float gain = 1f;
    private final short[] scratch = new short[Adpcm.FRAME_SAMPLES];
    public volatile int droppedLate, droppedOverflow;

    private volatile float radius = 40f;      // 0 = global mode: no distance falloff

    public void setGain(float g) { gain = g; }
    public void setRadius(float r) { radius = r; }

    /** Positional gains. dist in half blocks, bearing -128..127 (= -180..+177 degrees, + is the listener's right). out[0]=left, out[1]=right. */
    public static void gains(int dist, int bearing, float radius, float[] out) {
        float d = dist * 0.5f;
        float g = 1f;
        if (radius > 0f) {
            if (d >= radius) g = 0f;
            else if (d > 2f) { float k = 1f - (d - 2f) / Math.max(1f, radius - 2f); g = k * k; }
        }
        double a = bearing * Math.PI / 128.0;
        float pan = (float) Math.sin(a);
        if (d < 1.5f) pan *= d / 1.5f;                       // standing next to someone: no hard panning
        double th = (pan + 1f) * Math.PI / 4.0;
        float l = (float) Math.min(1.0, Math.cos(th) * 1.4142135);
        float r = (float) Math.min(1.0, Math.sin(th) * 1.4142135);
        double aa = Math.abs(a);
        float rear = aa > Math.PI / 2 ? 1f - 0.25f * (float) ((aa - Math.PI / 2) / (Math.PI / 2)) : 1f;
        out[0] = l * g * rear; out[1] = r * g * rear;
    }


    /** Queue one encoded frame (payload length FRAME_BYTES) from a talker. */
    public void push(int sender, int seq, byte[] data, int off, int len) { push(sender, seq, data, off, len, 0, 0); }

    public void push(int sender, int seq, byte[] data, int off, int len, int dist, int bearing) {
        float[] lr = new float[2]; gains(dist, bearing, radius, lr);
        short[] pcm = new short[Adpcm.FRAME_SAMPLES];
        if (!Adpcm.decode(data, off, len, pcm, 0)) return;
        synchronized (this) {
            Stream s = streams.get(sender);
            if (s == null) { s = new Stream(); streams.put(sender, s); }
            if (s.lastSeq >= 0) {
                int d = (short) (seq - s.lastSeq); // wrap-safe distance
                if (d <= 0) { droppedLate++; return; }
            }
            s.lastSeq = seq; s.idle = 0;
            s.q.add(new Frame(pcm, lr[0], lr[1]));
            while (s.q.size() > MAX_QUEUE) { s.q.remove(0); droppedOverflow++; }
        }
    }

    /** Mix one frame into out as interleaved stereo [L R L R ...], 2 * FRAME_SAMPLES values. Returns the number of talkers heard (0 = silence). */
    public synchronized int mix(short[] out) {
        int n = Adpcm.FRAME_SAMPLES;
        float[] accL = new float[n], accR = new float[n];
        int heard = 0;
        Iterator<Map.Entry<Integer, Stream>> it = streams.entrySet().iterator();
        while (it.hasNext()) {
            Stream s = it.next().getValue();
            if (!s.playing && s.q.size() >= PREBUFFER) s.playing = true;
            if (s.playing) {
                if (s.q.isEmpty()) { s.playing = false; }
                else {
                    Frame f = s.q.remove(0);
                    if (s.curL < 0) { s.curL = f.l; s.curR = f.r; }
                    for (int i = 0; i < n; i++) {   // ramp the gains across the frame so moving talkers do not click
                        float t = (i + 1) / (float) n;
                        float gl = s.curL + (f.l - s.curL) * t, gr = s.curR + (f.r - s.curR) * t;
                        accL[i] += f.pcm[i] * gl; accR[i] += f.pcm[i] * gr;
                    }
                    s.curL = f.l; s.curR = f.r;
                    heard++; s.idle = 0;
                }
            }
            if (!s.playing && s.q.isEmpty() && ++s.idle > IDLE_FRAMES) it.remove();
        }
        float g = gain;
        for (int i = 0; i < n; i++) {
            int vl = (int) (accL[i] * g), vr = (int) (accR[i] * g);
            out[2 * i] = (short) (vl > 32767 ? 32767 : (vl < -32768 ? -32768 : vl));
            out[2 * i + 1] = (short) (vr > 32767 ? 32767 : (vr < -32768 ? -32768 : vr));
        }
        return heard;
    }

    public synchronized int talkers() { return streams.size(); }
}
