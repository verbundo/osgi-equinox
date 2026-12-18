package local.mocks;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.AccessDeniedException;
import java.nio.file.CopyOption;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePattern;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.karaf.core.OsgiDefaultCamelContext;
import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.NamedResource;
import org.apache.sshd.common.cipher.BuiltinCiphers;
import org.apache.sshd.common.cipher.Cipher;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.kex.BuiltinDHFactories;
import org.apache.sshd.common.kex.KeyExchangeFactory;
import org.apache.sshd.common.mac.BuiltinMacs;
import org.apache.sshd.common.mac.Mac;
import org.apache.sshd.common.signature.BuiltinSignatures;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.server.ServerBuilder;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.config.keys.AuthorizedKeysAuthenticator;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.server.session.ServerSession;
import org.apache.sshd.sftp.server.FileHandle;
import org.apache.sshd.sftp.server.Handle;
import org.apache.sshd.sftp.server.SftpEventListener;
import org.apache.sshd.sftp.server.SftpFileSystemAccessor;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.apache.sshd.sftp.server.SftpSubsystemProxy;
import org.osgi.framework.BundleContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * SFTP server for BW SFTP activities, configured by the sftp.* settings of etc/local.mocks.cfg.
 *
 * Every user sees the folder sftp.root as "/": files put there can be downloaded, uploaded files land
 * there. Logins: any user name and password when sftp.users is empty, otherwise only the listed
 * "user:password" pairs; a listed "user" without password can only log in with a key. Public keys:
 * any key, or with sftp.authorized_keys only the keys in that OpenSSH authorized_keys file (re-read
 * when it changes), for any allowed user.
 *
 * Each operation is sent to the route "direct-vm:sftp-mock" (if one is deployed), with headers
 * SftpOperation (download, upload, remove, rmdir, mkdir, rename), SftpPath, SftpTarget (rename) and
 * SftpUser; for an upload the body is the file content. The route can make the operation fail by
 * setting the header SftpError to NO_SUCH_FILE, PERMISSION_DENIED, FILE_ALREADY_EXISTS or FAILURE
 * (and SftpErrorMessage). Downloads, removals, renames and mkdir fail before anything happens; a
 * failed upload is deleted and the client's close of the file fails. The header SftpDelayMs makes
 * the server wait that long before it answers the operation (for an upload: the client's close of
 * the file), e.g. longer than BW's SFTP timeout; with SftpError the operation fails after the wait.
 */
final class SftpMockServer {

    private static final Logger LOG = LoggerFactory.getLogger(SftpMockServer.class);
    static final String ENDPOINT = "direct-vm:sftp-mock?block=false";

    private final BundleContext bundleContext;
    private final MockSettings settings;
    private SshServer server;
    private CamelContext camel;
    private ProducerTemplate producer;
    private String runningConfig;
    private volatile AuthorizedKeysAuthenticator authorizedKeys;

    SftpMockServer(BundleContext bundleContext, MockSettings settings) {
        this.bundleContext = bundleContext;
        this.settings = settings;
    }

    /** Starts, restarts or stops the server to match the settings; user changes apply without a restart. */
    synchronized void apply() {
        String config = settings.sftpPort > 0
                ? settings.sftpHost + ":" + settings.sftpPort + "|" + settings.sftpRoot.toAbsolutePath() + "|" + settings.sftpHostKey.toAbsolutePath()
                : null;
        if (config != null && config.equals(runningConfig)) {
            return;
        }
        stop();
        if (config != null) {
            start(config);
        }
    }

    synchronized void stop() {
        try {
            if (server != null) {
                server.stop(true);
            }
        } catch (IOException e) {
            LOG.warn("Error stopping the SFTP mock server", e);
        }
        try {
            if (camel != null) {
                camel.stop();
            }
        } catch (Exception e) {
            LOG.warn("Error stopping the SFTP mock server's Camel context", e);
        }
        server = null;
        camel = null;
        producer = null;
        runningConfig = null;
    }

    private void start(String config) {
        Path root = settings.sftpRoot.toAbsolutePath().normalize();
        try {
            Files.createDirectories(root);
            Files.createDirectories(settings.sftpHostKey.toAbsolutePath().getParent());

            camel = new OsgiDefaultCamelContext(bundleContext);
            camel.getCamelContextExtension().setName("mock-sftp-server");
            camel.start();
            producer = camel.createProducerTemplate();

            SimpleGeneratorHostKeyProvider hostKey = new SimpleGeneratorHostKeyProvider(settings.sftpHostKey.toAbsolutePath());
            hostKey.setAlgorithm("RSA");
            hostKey.setKeySize(3072);

            server = SshServer.setUpDefaultServer();
            server.setHost(settings.sftpHost);
            server.setPort(settings.sftpPort);
            server.setKeyPairProvider(hostKey);
            allowOlderClients(server);
            server.setPasswordAuthenticator((user, password, session) -> passwordOk(user, password));
            server.setPublickeyAuthenticator((user, key, session) -> {
                if (!userKnown(user)) {
                    LOG.warn("SFTP mock: key login refused for user {} (not in sftp.users)", user);
                    return false;
                }
                return keyOk(user, key, session);
            });
            server.setFileSystemFactory(new VirtualFileSystemFactory(root));
            SftpSubsystemFactory sftp = new SftpSubsystemFactory.Builder()
                    .withFileSystemAccessor(new PlainFileAccessor()).build();
            sftp.addSftpEventListener(new Events());
            server.setSubsystemFactories(List.of(sftp));
            server.start();
            runningConfig = config;
            LOG.info("SFTP mock server listening on {}:{}, root {}", settings.sftpHost, settings.sftpPort, root);
        } catch (Exception e) {
            LOG.error("Could not start the SFTP mock server on {}:{}: {}", settings.sftpHost, settings.sftpPort, e.getMessage(), e);
            stop();
        }
    }

    /**
     * Adds the older algorithms that MINA SSHD leaves out by default (ssh-rsa signatures, SHA-1 key
     * exchanges and MACs, CBC ciphers): the SSH libraries in BW versions can need them. Fine for a mock.
     */
    private static void allowOlderClients(SshServer server) {
        List<KeyExchangeFactory> kex = new ArrayList<>(server.getKeyExchangeFactories());
        Set<String> have = names(kex);
        for (BuiltinDHFactories f : BuiltinDHFactories.VALUES) {
            if (f.isSupported() && have.add(f.getName())) {
                kex.add(ServerBuilder.DH2KEX.apply(f));
            }
        }
        server.setKeyExchangeFactories(kex);

        List<NamedFactory<Signature>> sigs = new ArrayList<>(server.getSignatureFactories());
        have = names(sigs);
        for (BuiltinSignatures f : BuiltinSignatures.VALUES) {
            if (f.isSupported() && have.add(f.getName())) {
                sigs.add(f);
            }
        }
        server.setSignatureFactories(sigs);

        List<NamedFactory<Mac>> macs = new ArrayList<>(server.getMacFactories());
        have = names(macs);
        for (BuiltinMacs f : BuiltinMacs.VALUES) {
            if (f.isSupported() && have.add(f.getName())) {
                macs.add(f);
            }
        }
        server.setMacFactories(macs);

        List<NamedFactory<Cipher>> ciphers = new ArrayList<>(server.getCipherFactories());
        have = names(ciphers);
        for (BuiltinCiphers f : BuiltinCiphers.VALUES) {
            if (f != BuiltinCiphers.none && f.isSupported() && have.add(f.getName())) {
                ciphers.add(f);
            }
        }
        server.setCipherFactories(ciphers);
    }

    private static Set<String> names(List<? extends NamedResource> list) {
        Set<String> s = new HashSet<>();
        for (NamedResource r : list) {
            s.add(r.getName());
        }
        return s;
    }

    // ---- logins

    private boolean passwordOk(String user, String password) {
        String users = settings.sftpUsers;
        if (users.isEmpty()) {
            return true;
        }
        for (String pair : users.split(",")) {
            String p = pair.trim();
            int i = p.indexOf(':');
            if (i > 0 && p.substring(0, i).trim().equals(user) && p.substring(i + 1).equals(password)) {
                return true;
            }
        }
        if (userKnown(user)) {
            LOG.warn("SFTP mock: password login refused for user {}: wrong password, or a key-only user (no password in sftp.users)", user);
        } else {
            LOG.warn("SFTP mock: login refused for user {} (not in sftp.users)", user);
        }
        return false;
    }

    /** Any key without sftp.authorized_keys, otherwise only the keys in that file. */
    private boolean keyOk(String user, PublicKey key, ServerSession session) {
        Path file = settings.sftpAuthorizedKeys;
        if (file == null) {
            return true;
        }
        Path abs = file.toAbsolutePath().normalize();
        AuthorizedKeysAuthenticator a = authorizedKeys;
        if (a == null || !a.getPath().equals(abs)) {
            a = new AuthorizedKeysAuthenticator(abs);
            authorizedKeys = a;
        }
        if (!Files.isRegularFile(abs)) {
            LOG.warn("SFTP mock: key login refused for user {}: sftp.authorized_keys {} does not exist", user, abs);
            return false;
        }
        boolean ok = a.authenticate(user, key, session);
        if (!ok) {
            LOG.warn("SFTP mock: key login refused for user {}: the key is not in {}", user, abs);
        }
        return ok;
    }

    private boolean userKnown(String user) {
        String users = settings.sftpUsers;
        if (users.isEmpty()) {
            return true;
        }
        for (String pair : users.split(",")) {
            String p = pair.trim();
            int i = p.indexOf(':');
            if ((i > 0 ? p.substring(0, i).trim() : p).equals(user)) {
                return true;
            }
        }
        return false;
    }

    // ---- operations, sent to the route

    /** Sends one operation to the route; throws if the route set SftpError. */
    private void notifyRoute(String operation, ServerSession session, Path path, Path target, byte[] body) throws IOException {
        ProducerTemplate p = producer;
        if (p == null) {
            return;
        }
        String virtualPath = virtual(path);
        Exchange ex = p.send(ENDPOINT, ExchangePattern.InOut, e -> {
            e.getMessage().setHeader("SftpOperation", operation);
            e.getMessage().setHeader("SftpPath", virtualPath);
            if (target != null) {
                e.getMessage().setHeader("SftpTarget", virtual(target));
            }
            e.getMessage().setHeader("SftpUser", session.getUsername());
            if (body != null) {
                e.getMessage().setHeader("SftpSize", body.length);
                e.getMessage().setBody(body);
            }
        });
        if (ex.getException() != null) {
            LOG.warn("SFTP mock: the sftp-mock route failed for {} {}: {}", operation, virtualPath, ex.getException().toString());
            throw new IOException("SFTP mock route failed: " + ex.getException().getMessage());
        }
        delay(ex.getMessage().getHeader("SftpDelayMs", String.class), operation, virtualPath);
        String error = ex.getMessage().getHeader("SftpError", String.class);
        if (error == null || error.isBlank()) {
            return;
        }
        String message = ex.getMessage().getHeader("SftpErrorMessage", String.class);
        LOG.info("SFTP mock: {} {} fails with {} (set by the sftp-mock route)", operation, virtualPath, error);
        switch (error.trim().toUpperCase()) {
            case "NO_SUCH_FILE" -> throw new NoSuchFileException(virtualPath, null, message);
            case "PERMISSION_DENIED" -> throw new AccessDeniedException(virtualPath, null, message);
            case "FILE_ALREADY_EXISTS" -> throw new FileAlreadyExistsException(virtualPath, null, message);
            default -> throw new IOException(message != null ? message : "Failure (SftpError " + error.trim() + ")");
        }
    }

    /**
     * Waits SftpDelayMs before the operation is answered: a slow server, for BW's SFTP timeout. Only
     * this session's SFTP requests wait; the SSH connection keeps answering keep-alives.
     */
    private static void delay(String delayMs, String operation, String virtualPath) throws IOException {
        if (delayMs == null || delayMs.isBlank()) {
            return;
        }
        long ms;
        try {
            ms = Long.parseLong(delayMs.trim());
        } catch (NumberFormatException e) {
            LOG.warn("SFTP mock: ignoring SftpDelayMs '{}' for {} {}: not a number of milliseconds", delayMs, operation, virtualPath);
            return;
        }
        if (ms <= 0) {
            return;
        }
        LOG.info("SFTP mock: {} {} answered after {} ms (SftpDelayMs set by the sftp-mock route)", operation, virtualPath, ms);
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("SFTP mock: delay of " + operation + " " + virtualPath + " interrupted");
        }
    }

    /** The path as the SFTP client sees it: "/" is sftp.root. */
    private static String virtual(Path path) {
        String s = path.toString().replace('\\', '/');
        return s.startsWith("/") ? s : "/" + s;
    }

    private static boolean isUpload(FileHandle h) {
        Set<StandardOpenOption> o = h.getOpenOptions();
        return o.contains(StandardOpenOption.WRITE) || o.contains(StandardOpenOption.APPEND);
    }

    /**
     * Opens files directly. MINA SSHD's default needs a SecureDirectoryStream to open a file without
     * following links, which Windows does not have: an upload whose open request carries the file size
     * (WinSCP) then fails with "Unsupported operation requested" and leaves an empty file.
     */
    private static final class PlainFileAccessor implements SftpFileSystemAccessor {

        @Override
        public SeekableByteChannel openFile(SftpSubsystemProxy subsystem, FileHandle fileHandle, Path file, String handle,
                Set<? extends OpenOption> options, FileAttribute<?>... attrs) throws IOException {
            return FileChannel.open(file, options, attrs);
        }
    }

    private final class Events implements SftpEventListener {

        @Override
        public void opening(ServerSession session, String remoteHandle, Handle localHandle) throws IOException {
            if (localHandle instanceof FileHandle h && !isUpload(h)) {
                notifyRoute("download", session, h.getFile(), null, null);
            }
        }

        @Override
        public void closed(ServerSession session, String remoteHandle, Handle localHandle, Throwable thrown) throws IOException {
            // closed() is also called with the exception when this method throws: nothing to do then
            if (thrown == null && localHandle instanceof FileHandle h && isUpload(h)) {
                Path file = h.getFile();
                try {
                    notifyRoute("upload", session, file, null, Files.readAllBytes(file));
                } catch (IOException e) {
                    Files.deleteIfExists(file);
                    throw e;
                }
            }
        }

        @Override
        public void removing(ServerSession session, Path path, boolean isDirectory) throws IOException {
            notifyRoute(isDirectory ? "rmdir" : "remove", session, path, null, null);
        }

        @Override
        public void moving(ServerSession session, Path srcPath, Path dstPath, Collection<CopyOption> opts) throws IOException {
            notifyRoute("rename", session, srcPath, dstPath, null);
        }

        @Override
        public void creating(ServerSession session, Path path, Map<String, ?> attrs) throws IOException {
            notifyRoute("mkdir", session, path, null, null);
        }
    }
}
