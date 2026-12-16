package local.mocks;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Dictionary;

/** Settings from etc/local.mocks.cfg (PID local.mocks); relative paths are relative to the Equinox folder. */
public final class MockSettings {

    public static final String PID = "local.mocks";

    volatile String httpHost = "0.0.0.0";
    volatile int httpPort = 8181;
    volatile Path mocksDir = Paths.get("mocks");
    volatile Path recordingsDir = Paths.get("recordings");
    // SFTP mock server (SftpMockServer); port 0 turns it off
    volatile String sftpHost = "0.0.0.0";
    volatile int sftpPort = 2022;
    volatile Path sftpRoot = Paths.get("sftp");
    volatile String sftpUsers = "";
    volatile Path sftpAuthorizedKeys;   // null: any public key
    volatile Path sftpHostKey = Paths.get("configuration", "sftp", "hostkey.pem");

    void update(Dictionary<String, ?> cfg) {
        if (cfg == null) {
            return;
        }
        httpHost = str(cfg, "http.host", httpHost);
        httpPort = Integer.parseInt(str(cfg, "http.port", String.valueOf(httpPort)));
        mocksDir = Paths.get(str(cfg, "mocks.dir", mocksDir.toString()));
        recordingsDir = Paths.get(str(cfg, "recordings.dir", recordingsDir.toString()));
        sftpHost = str(cfg, "sftp.host", sftpHost);
        sftpPort = Integer.parseInt(str(cfg, "sftp.port", String.valueOf(sftpPort)));
        sftpRoot = Paths.get(str(cfg, "sftp.root", sftpRoot.toString()));
        Object users = cfg.get("sftp.users");
        sftpUsers = users == null ? "" : users.toString().trim();
        sftpHostKey = Paths.get(str(cfg, "sftp.hostkey", sftpHostKey.toString()));
        String keys = str(cfg, "sftp.authorized_keys", "");
        sftpAuthorizedKeys = keys.isEmpty() ? null : Paths.get(keys);
    }

    /** Resolves a directory given in a route header against a base directory (absolute paths are kept). */
    static Path resolve(Path base, String dir) {
        if (dir == null || dir.isEmpty()) {
            return base;
        }
        Path p = Paths.get(dir);
        return p.isAbsolute() ? p : base.resolve(p);
    }

    private static String str(Dictionary<String, ?> cfg, String key, String def) {
        Object v = cfg.get(key);
        return v == null || v.toString().trim().isEmpty() ? def : v.toString().trim();
    }

    @Override
    public String toString() {
        return "http=" + httpHost + ":" + httpPort + ", mocks.dir=" + mocksDir.toAbsolutePath()
                + ", recordings.dir=" + recordingsDir.toAbsolutePath()
                + ", sftp=" + (sftpPort > 0 ? sftpHost + ":" + sftpPort + " root " + sftpRoot.toAbsolutePath() : "off");
    }
}
