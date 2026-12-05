package voicechat;

/** IMA/DVI ADPCM codec (4 bits per sample), original implementation. 16-bit mono PCM <-> 4-bit codes. */
public final class Adpcm {
    private static final int[] STEP = {
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
        157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411,
        1552, 1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493,
        10442, 11487, 12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767};
    private static final int[] INDEX = {-1, -1, -1, -1, 2, 4, 6, 8};

    /** Samples per frame (20 ms at 16 kHz). */
    public static final int FRAME_SAMPLES = 320;
    /** Encoded frame size: 2 byte predictor + 1 byte index + 160 bytes of nibbles. */
    public static final int FRAME_BYTES = 3 + FRAME_SAMPLES / 2;

    private Adpcm() {}

    /** Encode exactly FRAME_SAMPLES samples. Each frame is self-contained (own predictor/index), so a lost packet never desyncs the stream. */
    public static byte[] encode(short[] pcm, int off, int prevSample) {
        byte[] out = new byte[FRAME_BYTES];
        int pred = clamp16(prevSample);
        int idx = 0;
        // pick the start index from the first step difference so the first samples are not distorted
        int d0 = Math.abs(pcm[off] - pred);
        while (idx < 88 && STEP[idx] < d0 / 2) idx++;
        out[0] = (byte) pred; out[1] = (byte) (pred >> 8); out[2] = (byte) idx;
        for (int i = 0; i < FRAME_SAMPLES; i++) {
            int step = STEP[idx];
            int diff = pcm[off + i] - pred;
            int code = 0;
            if (diff < 0) { code = 8; diff = -diff; }
            int dq = step >> 3;
            if (diff >= step) { code |= 4; diff -= step; dq += step; }
            if (diff >= (step >> 1)) { code |= 2; diff -= step >> 1; dq += step >> 1; }
            if (diff >= (step >> 2)) { code |= 1; dq += step >> 2; }
            pred = clamp16((code & 8) != 0 ? pred - dq : pred + dq);
            idx += INDEX[code & 7];
            if (idx < 0) idx = 0; else if (idx > 88) idx = 88;
            int bi = 3 + (i >> 1);
            if ((i & 1) == 0) out[bi] = (byte) code; else out[bi] |= (byte) (code << 4);
        }
        return out;
    }

    /** Decode one frame into FRAME_SAMPLES samples. Returns false when the data is malformed. */
    public static boolean decode(byte[] in, int off, int len, short[] out, int outOff) {
        if (len != FRAME_BYTES) return false;
        int pred = (short) ((in[off] & 0xff) | (in[off + 1] << 8));
        int idx = in[off + 2] & 0xff;
        if (idx > 88) return false;
        for (int i = 0; i < FRAME_SAMPLES; i++) {
            int b = in[off + 3 + (i >> 1)] & 0xff;
            int code = ((i & 1) == 0) ? (b & 15) : (b >> 4);
            int step = STEP[idx];
            int dq = step >> 3;
            if ((code & 4) != 0) dq += step;
            if ((code & 2) != 0) dq += step >> 1;
            if ((code & 1) != 0) dq += step >> 2;
            pred = clamp16((code & 8) != 0 ? pred - dq : pred + dq);
            idx += INDEX[code & 7];
            if (idx < 0) idx = 0; else if (idx > 88) idx = 88;
            out[outOff + i] = (short) pred;
        }
        return true;
    }

    private static int clamp16(int v) { return v > 32767 ? 32767 : (v < -32768 ? -32768 : v); }
}
