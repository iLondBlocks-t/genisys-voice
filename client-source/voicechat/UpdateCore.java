package voicechat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Update logic without any Android classes, so it can be tested on a normal JVM. */
public final class UpdateCore {
    public static final String MANIFEST_URL = "https://raw.githubusercontent.com/iLondBlocks-t/genisys-voice/main/version.json";
    static final int MAX_APK = 200 * 1024 * 1024;

    public interface Progress { void on(long done, long total); }

    public static final class Manifest {
        public int versionCode;
        public String versionName = "";
        public String url = "";
        public String sha256 = "";
        public long size;
        public String notes = "";
    }

    /** The manifest is a flat JSON object: {"versionCode":8,"versionName":"v8","url":"https://...","sha256":"..","size":123,"notes":".."}. */
    public static Manifest parse(String json) {
        if (json == null) return null;
        Manifest m = new Manifest();
        String vc = str(json, "versionCode", true);
        if (vc == null) return null;
        try { m.versionCode = Integer.parseInt(vc.trim()); } catch (Exception e) { return null; }
        m.url = nz(str(json, "url", false));
        m.sha256 = nz(str(json, "sha256", false)).toLowerCase();
        m.versionName = nz(str(json, "versionName", false));
        m.notes = nz(str(json, "notes", false));
        String sz = str(json, "size", true);
        if (sz != null) try { m.size = Long.parseLong(sz.trim()); } catch (Exception e) { m.size = 0; }
        if (m.url.length() == 0 || !m.sha256.matches("[0-9a-f]{64}")) return null;
        return m;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String str(String json, String key, boolean num) {
        Pattern p = num ? Pattern.compile("\"" + key + "\"\\s*:\\s*(-?\\d+)")
                        : Pattern.compile("\"" + key + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        Matcher m = p.matcher(json);
        if (!m.find()) return null;
        String v = m.group(1);
        return num ? v : v.replace("\\n", "\n").replace("\\\"", "\"").replace("\\/", "/").replace("\\\\", "\\");
    }

    public static boolean allowedUrl(String u, boolean allowHttp) {
        String l = u.toLowerCase();
        return l.startsWith("https://") || (allowHttp && l.startsWith("http://"));
    }

    private static HttpURLConnection open(String u, boolean allowHttp) throws Exception {
        String cur = u;
        for (int i = 0; i < 6; i++) {
            if (!allowedUrl(cur, allowHttp)) throw new Exception("blocked non-https url");
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "GenisysUpdater");
            c.setRequestProperty("Cache-Control", "no-cache");
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new Exception("redirect without location");
                cur = new URL(new URL(cur), loc).toString();
                continue;
            }
            if (code != 200) { c.disconnect(); throw new Exception("HTTP " + code); }
            return c;
        }
        throw new Exception("too many redirects");
    }

    public static String fetchText(String url, boolean allowHttp) throws Exception {
        HttpURLConnection c = open(url, allowHttp);
        try {
            InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) { bo.write(b, 0, n); if (bo.size() > 65536) throw new Exception("manifest too large"); }
            return new String(bo.toByteArray(), "UTF-8");
        } finally { c.disconnect(); }
    }

    /** Downloads to dest (via dest.part), checks size and sha256, then renames. Throws on any mismatch and leaves no file. */
    public static void download(Manifest m, File dest, boolean allowHttp, Progress pr) throws Exception {
        File part = new File(dest.getPath() + ".part");
        part.delete(); dest.delete();
        HttpURLConnection c = open(m.url, allowHttp);
        try {
            long total = c.getContentLength();
            if (total <= 0) total = m.size;
            if (total > MAX_APK) throw new Exception("file too large");
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            InputStream in = c.getInputStream();
            OutputStream out = new FileOutputStream(part);
            long done = 0; byte[] b = new byte[32768]; int n; long lastRep = 0;
            try {
                while ((n = in.read(b)) > 0) {
                    out.write(b, 0, n); md.update(b, 0, n); done += n;
                    if (done > MAX_APK) throw new Exception("file too large");
                    if (pr != null && done - lastRep > 200000) { lastRep = done; pr.on(done, total); }
                }
            } finally { out.close(); }
            if (pr != null) pr.on(done, total);
            if (m.size > 0 && done != m.size) throw new Exception("size does not match the manifest");
            if (!hex(md.digest()).equals(m.sha256)) throw new Exception("sha256 does not match the manifest");
            if (!part.renameTo(dest)) throw new Exception("could not save the file");
        } catch (Exception e) {
            part.delete(); dest.delete();
            throw e;
        } finally { c.disconnect(); }
    }

    public static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }
}
