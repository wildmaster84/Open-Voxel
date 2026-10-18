package net.openvoxel.client;

import java.util.HashMap;
import java.util.Map;

/**
 * Launcher-passed identity + engine args. The launcher starts the jar with:
 *   --username X --uuid Y --token T --authserver https://open-voxel.net
 * plus engine args: --vsync N --render-distance N
 *
 * The device id is deliberately NOT an arg (command lines are readable by
 * any process on the machine): the game derives it locally from the OS
 * machine UUID, the exact value the launcher derives and pins at login.
 */
public class SessionInfo {
    public final String username;   // null = offline mode (no launcher login)
    public final String uuid;
    public final String token;
    public final String authServer;
    /** Device fingerprint for the session lock, always derived locally. */
    public final String deviceId;
    public final int vsync;
    public final int renderDistance;

    private SessionInfo(Map<String, String> args) {
        this.username = args.get("username");
        this.uuid = args.get("uuid");
        this.token = args.get("token");
        this.authServer = args.getOrDefault("authserver", "https://open-voxel.net");
        this.deviceId = localDeviceId();
        this.vsync = parseInt(args.get("vsync"), 1);
        this.renderDistance = parseInt(args.get("render-distance"), 12);
    }

    public boolean isLoggedIn() { return username != null && token != null; }

    /** sha256 of the OS machine UUID (Windows MachineGuid, Linux
     *  /etc/machine-id), trimmed + lowercased — MUST stay byte-identical
     *  to the launcher's derivation (src/DeviceId.h). If neither source
     *  is readable, a random id persisted in the user home so it stays
     *  stable per machine. */
    private static String localDeviceId() {
        try {
            String raw = null;
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("win")) {
                Process p = new ProcessBuilder("reg", "query",
                        "HKLM\\SOFTWARE\\Microsoft\\Cryptography", "/v", "MachineGuid").start();
                String out = new String(p.getInputStream().readAllBytes());
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("MachineGuid\\s+REG_SZ\\s+(\\S+)").matcher(out);
                if (m.find()) raw = m.group(1);
            } else {
                java.io.File f = new java.io.File("/etc/machine-id");
                if (f.isFile()) raw = new String(java.nio.file.Files.readAllBytes(f.toPath())).trim();
            }
            if (raw != null && !raw.isEmpty())
                return "sha256:" + sha256(raw.trim().toLowerCase(java.util.Locale.ROOT));
        } catch (Exception ignored) {}
        try { // persisted random fallback
            java.io.File f = new java.io.File(System.getProperty("user.home"), ".openvoxel-device");
            if (f.isFile()) return new String(java.nio.file.Files.readAllBytes(f.toPath())).trim();
            String id = "rand:" + java.util.UUID.randomUUID().toString().replace("-", "")
                    + java.util.UUID.randomUUID().toString().substring(0, 8);
            java.nio.file.Files.writeString(f.toPath(), id);
            return id;
        } catch (Exception e) {
            return "rand:" + java.util.UUID.randomUUID(); // unstable last resort
        }
    }

    private static String sha256(String s) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        return sb.toString();
    }

    public static SessionInfo fromArgs(String[] argv) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < argv.length; i++) {
            String arg = argv[i];
            if (arg.startsWith("--")) {
                String key = arg.substring(2);
                String value = "true";
                if (i + 1 < argv.length && !argv[i + 1].startsWith("--")) {
                    value = argv[++i];
                }
                map.put(key, value);
            }
        }
        return new SessionInfo(map);
    }

    private static int parseInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s); }
        catch (NumberFormatException e) { return def; }
    }
}
