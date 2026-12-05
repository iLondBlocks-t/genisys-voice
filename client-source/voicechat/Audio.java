package voicechat;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;

/** Microphone capture and speaker playback threads. */
public final class Audio {
    public static final int RATE = 16000;
    private final Mixer mixer;
    private volatile VoiceClient client;
    private volatile RelayClient relay;
    private volatile boolean talking;       // push to talk pressed, or open mic enabled
    private volatile boolean openMic;
    private volatile boolean muted;
    private volatile boolean micRun, spkRun;
    private volatile int level;             // last mic peak 0..32767, for the button animation
    private volatile boolean micFailed;
    private volatile boolean sendingNow;
    private Thread micT, spkT;
    private final Vad vad = new Vad();

    public Audio(Mixer m) { mixer = m; }
    public void setClient(VoiceClient c) { client = c; }
    public void setRelay(RelayClient r) { relay = r; }
    /** UDP first; when the game-port voice is not connected the frame goes through the relay instead. */
    private void out(VoiceClient c, short[] f) {
        if (c != null && c.getState() == VoiceClient.CONNECTED) { c.sendFrame(f, 0); return; }
        RelayClient r = relay; if (r != null) r.sendFrame(f, 0);
    }
    public void setTalking(boolean t) { talking = t; }
    public void setOpenMic(boolean o) { openMic = o; }
    public void setMuted(boolean m) { muted = m; }
    public boolean isMuted() { return muted; }
    public int getLevel() { return level; }
    public boolean micFailed() { return micFailed; }
    public boolean isSending() { return micRun && sendingNow && !micFailed; }
    public void setSensitivity(float s) { vad.sensitivity = s; }

    public void start() {
        if (!micRun) { micRun = true; micFailed = false; micT = new Thread(new Runnable() { public void run() { mic(); } }, "voice-mic"); micT.start(); }
        if (!spkRun) { spkRun = true; spkT = new Thread(new Runnable() { public void run() { speaker(); } }, "voice-spk"); spkT.start(); }
    }

    public void stop() { micRun = false; spkRun = false; level = 0; }

    private void mic() {
        AudioRecord rec = null;
        try {
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            int buf = Math.max(min, Adpcm.FRAME_SAMPLES * 2 * 4);
            // VOICE_COMMUNICATION turns on the phone's echo cancellation on most devices
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
                rec.release();
                rec = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, buf);
            }
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) { micFailed = true; Diag.log("mic: AudioRecord not initialised (permission denied or mic busy)"); return; }
            try { if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.getAudioSessionId()); } catch (Throwable t) { }
            try { if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.getAudioSessionId()); } catch (Throwable t) { }
            rec.startRecording();
            Diag.log("mic recording started");
            short[] f = new short[Adpcm.FRAME_SAMPLES];
            while (micRun) {
                int got = 0;
                while (got < f.length && micRun) {
                    int n = rec.read(f, got, f.length - got);
                    if (n <= 0) { Thread.sleep(5); if (n < 0) { micFailed = true; return; } } else got += n;
                }
                if (got < f.length) break;
                int peak = 0;
                for (int i = 0; i < f.length; i++) { int a = Math.abs(f[i]); if (a > peak) peak = a; }
                level = peak;
                VoiceClient c = client;
                if (openMic) {
                    if (muted) { vad.reset(); sendingNow = false; continue; }
                    short[][] fr = vad.process(f, f.length);   // noise gate, hangover, pre-roll
                    sendingNow = vad.isOpen();
                    for (int k = 0; k < fr.length; k++) out(c, fr[k]);
                } else {
                    sendingNow = talking;
                    if (talking) out(c, f);
                }
            }
        } catch (Throwable t) {
            micFailed = true; Diag.err("mic thread", t);
        } finally {
            if (rec != null) { try { rec.stop(); } catch (Throwable t) { } rec.release(); }
            micRun = false;
        }
    }

    private void speaker() {
        AudioTrack tr = null;
        try {
            int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
            tr = new AudioTrack(AudioManager.STREAM_MUSIC, RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, Adpcm.FRAME_SAMPLES * 2 * 2 * 4), AudioTrack.MODE_STREAM);
            tr.play();
            Diag.log("speaker started");
            short[] out = new short[Adpcm.FRAME_SAMPLES * 2];
            while (spkRun) {
                mixer.mix(out);
                tr.write(out, 0, out.length); // blocks, which paces the loop at 20 ms per frame
            }
        } catch (Throwable t) {
            Diag.err("speaker thread", t);
        } finally {
            if (tr != null) { try { tr.stop(); } catch (Throwable t) { } tr.release(); }
            spkRun = false;
        }
    }
}
