package voicechat;

/** Wire format (every datagram is preceded by one 0xFA byte, left out of the table below). All integers are big endian.
 *  client -> server: HELLO  [01]['M','C','V','C'][ver][token ascii]      (sent every 2 s until ACK, then every 5 s)
 *                    AUDIO  [02][seq u16][adpcm frame]
 *                    BYE    [03]
 *  server -> client: ACK    [81][client id u16][flags][radius u8]   flags bit0 = proximity mode, radius in blocks (optional byte)
 *                    AUDIO  [82][speaker id u16][seq u16][adpcm frame]                       (no position: played centred, full volume)
 *                    AUDIO3 [83][speaker id u16][seq u16][dist u8][bearing s8][adpcm frame]
 *                           dist = distance in half blocks (255 = 127.5+ blocks), bearing = relative direction, -128..127 = -180..+177 degrees, 0 = straight ahead, positive = to the listener's right
 *                    ERR    [8F][code]  1 = bad code, 2 = player not online, 3 = muted by admin, 4 = rate limit
 */
public final class Proto {
    public static final int VERSION = 1;
    public static final int C_HELLO = 1, C_AUDIO = 2, C_BYE = 3;
    public static final int S_ACK = 0x81, S_AUDIO = 0x82, S_AUDIO3 = 0x83, S_ERR = 0x8F;
    public static final byte[] MAGIC = {'M', 'C', 'V', 'C'};
    /** First byte of every datagram in both directions. Not a RakNet packet id, so the game server hands these to the voice plugin. */
    public static final byte MAGIC_BYTE = (byte) 0xFA;
    private Proto() {}

    public static byte[] wrap(byte[] msg) {
        byte[] b = new byte[msg.length + 1];
        b[0] = MAGIC_BYTE; System.arraycopy(msg, 0, b, 1, msg.length);
        return b;
    }

    public static byte[] hello(String token) {
        byte[] t = token.getBytes();
        byte[] b = new byte[6 + t.length];
        b[0] = C_HELLO; System.arraycopy(MAGIC, 0, b, 1, 4); b[5] = VERSION;
        System.arraycopy(t, 0, b, 6, t.length);
        return b;
    }

    public static byte[] audio(int seq, byte[] frame) {
        byte[] b = new byte[3 + frame.length];
        b[0] = C_AUDIO; b[1] = (byte) (seq >> 8); b[2] = (byte) seq;
        System.arraycopy(frame, 0, b, 3, frame.length);
        return b;
    }
}
