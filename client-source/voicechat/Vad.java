package voicechat;

/** Voice activity detector for the open mic: adaptive noise floor, attack, hangover and pre-roll. Pure Java, unit tested. */
public final class Vad {
    public static final int MIN_THRESH = 350;     // never open below this RMS (quiet rooms still need a floor)
    public static final int HANG_FRAMES = 20;     // 400 ms of audio kept after speech stops
    public static final int ATTACK_FRAMES = 2;    // loud frames in a row before the gate opens (rejects clicks)
    public static final int PREROLL = 3;          // frames sent from before the gate opened (60 ms)
    public static final int WINDOW = 150;         // 3 s: the noise floor follows the quietest frame in this window
    public static final int CALIBRATE = 25;       // first 0.5 s after start: listen only, never open
    private static final float FLOOR_CAP = 1500f; // a very noisy room must not push the gate above normal speech
    private float floor = 120f;                   // running estimate of background RMS
    private final int[] hist = new int[WINDOW];
    private int hpos, hcount;
    private int loud, hang;
    private boolean open;
    private final short[][] ring = new short[PREROLL][];
    private int ringPos, ringCount;
    public volatile float sensitivity = 1f;       // 0.5 = needs louder speech, 2 = picks up quieter speech

    public static int rms(short[] f, int n) {
        long s = 0;
        for (int i = 0; i < n; i++) s += (long) f[i] * f[i];
        return (int) Math.sqrt(s / (double) Math.max(1, n));
    }

    public float threshold() { return Math.max(MIN_THRESH / sensitivity, floor * 3.2f / sensitivity); }
    public boolean isOpen() { return open; }
    public float floor() { return floor; }

    /** Feed one frame. Returns the frames to transmit now (0 when the gate is closed, up to PREROLL + 1 when it just opened). */
    public short[][] process(short[] f, int n) {
        int r = rms(f, n);
        hist[hpos] = r; hpos = (hpos + 1) % WINDOW; if (hcount < WINDOW) hcount++;
        int mn = Integer.MAX_VALUE; for (int i = 0; i < hcount; i++) if (hist[i] < mn) mn = hist[i];
        if (hcount <= CALIBRATE) floor = mn; else floor += (mn - floor) * (mn > floor ? 0.05f : 0.3f);
        if (floor < 20f) floor = 20f;
        if (floor > FLOOR_CAP) floor = FLOOR_CAP;
        boolean above = r > threshold() && hcount > CALIBRATE;
        short[] copy = new short[n]; System.arraycopy(f, 0, copy, 0, n);
        if (open) {
            if (above) { hang = HANG_FRAMES; }
            else if (--hang <= 0) { open = false; loud = 0; stash(copy); return new short[0][]; }
            return new short[][]{copy};
        }
        if (above) loud++; else loud = 0;
        if (loud >= ATTACK_FRAMES) {
            open = true; hang = HANG_FRAMES; loud = 0;
            short[][] out = new short[ringCount + 1][];
            for (int i = 0; i < ringCount; i++) out[i] = ring[(ringPos - ringCount + i + PREROLL * 2) % PREROLL];
            out[ringCount] = copy; ringCount = 0;
            return out;
        }
        stash(copy);
        return new short[0][];
    }

    private void stash(short[] c) {
        ring[ringPos] = c; ringPos = (ringPos + 1) % PREROLL; if (ringCount < PREROLL) ringCount++;
    }

    public void reset() { open = false; loud = 0; hang = 0; ringCount = 0; }   // keeps the learned noise floor
}
