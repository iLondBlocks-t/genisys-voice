package voicechat;

/** Parsing of what the player types in the settings dialog. */
public final class Addr {
    public final String host; public final int port;
    private Addr(String h, int p) { host = h; port = p; }

    /** Accepts "host", "host:port", "udp://host:port", "  Host.Example.com  " . A port in the address wins over the port field. */
    public static Addr parse(String address, String portField, int defaultPort) {
        String a = address == null ? "" : address.trim();
        int i = a.indexOf("://"); if (i >= 0) a = a.substring(i + 3);
        int slash = a.indexOf('/'); if (slash >= 0) a = a.substring(0, slash);
        a = a.replace(" ", "");
        int port = parsePort(portField, defaultPort);
        int c = a.lastIndexOf(':');
        if (c > 0 && c == a.indexOf(':') && c < a.length() - 1) { // single colon: host:port (IPv6 literals are not supported)
            int p = parsePort(a.substring(c + 1), -1);
            if (p > 0) { port = p; a = a.substring(0, c); }
        } else if (c == a.length() - 1 && c > 0) a = a.substring(0, c);
        return new Addr(a, port);
    }

    private static int parsePort(String s, int def) {
        try { int p = Integer.parseInt(s.trim()); return p >= 1 && p <= 65535 ? p : def; } catch (Exception e) { return def; }
    }

    /** "ab-cd 23 ef" -> "ABCD23EF" */
    public static String code(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) { char c = s.charAt(i); if (Character.isLetterOrDigit(c) && c < 128) b.append(Character.toUpperCase(c)); }
        return b.toString();
    }
}
