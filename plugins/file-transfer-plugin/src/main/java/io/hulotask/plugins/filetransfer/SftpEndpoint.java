package io.hulotask.plugins.filetransfer;

import com.jcraft.jsch.*;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;

/** A folder of an SFTP server. */
final class SftpEndpoint implements Endpoint {
    /** How servers are recognised: by the fingerprint of the task, else the known_hosts file, else refused. */
    record Trust(String knownHosts, boolean acceptUnknown) {}
    record Login(String host, int port, String user, String password, String certificate, String fingerprint) {
        @Override public String toString() { return user + "@" + host + ":" + port; }
    }

    private static final int CONNECT_MS = 15_000, ALIVE_MS = 20_000;

    private final Login login;
    private final Session session;
    private final ChannelSftp sftp;
    private final String root;
    private final Set<String> folders = new HashSet<>();
    private String skipped;

    SftpEndpoint(Login login, Trust trust, String path, boolean create, Consumer<String> log) throws Exception {
        this.login = login;
        JSch ssh = new JSch();
        if (login.certificate() != null) {
            if (!Files.isRegularFile(Path.of(login.certificate())))
                throw new NoSuchFileException("Certificate not found on the orchestrator's machine: " + login.certificate());
            ssh.addIdentity(login.certificate(), login.password());
        }
        if (trust.knownHosts() != null) ssh.setKnownHosts(trust.knownHosts());
        session = ssh.getSession(login.user(), login.host(), login.port());
        HostKeys keys = new HostKeys(login.fingerprint(), trust, ssh.getHostKeyRepository(), log);
        session.setHostKeyRepository(keys);
        session.setConfig("StrictHostKeyChecking", "yes");
        session.setConfig("PreferredAuthentications", login.certificate() == null ? "password,keyboard-interactive" : "publickey");
        if (login.certificate() == null) session.setPassword(login.password());
        session.setServerAliveInterval(ALIVE_MS);
        session.setServerAliveCountMax(3);
        try {
            try {
                session.connect(CONNECT_MS);
            } catch (JSchException e) {
                if (keys.refusal != null) throw new IOException(keys.refusal);
                throw new IOException("Connection to " + login + " failed: " + e.getMessage(), e);
            }
            sftp = (ChannelSftp) session.openChannel("sftp");
            sftp.connect(CONNECT_MS);
            String folder = path.startsWith("/") ? path : sftp.getHome() + "/" + path;
            if (create) createFolders(folder);
            try {
                root = sftp.realpath(folder);
                if (!sftp.stat(quote(root)).isDir()) throw new IOException("Not a folder on " + login.host() + ": " + path);
            } catch (SftpException e) {
                throw new IOException("Folder not found on " + login.host() + ": " + path, e);
            }
        } catch (Exception e) {
            session.disconnect();
            throw e;
        }
    }

    @Override public String location() { return root; }
    @Override public void skip(String location) { skipped = location; }
    String server() { return login.host().toLowerCase(Locale.ROOT) + ":" + login.port(); }

    /** JSch expands wildcards in most paths: a file named "*" must not designate its neighbours. */
    static String quote(String path) { return path.replaceAll("([\\\\*?])", "\\\\$1"); }
    private String full(String file) { return root.equals("/") ? "/" + file : root + "/" + file; }

    @Override public List<String> list(NamePattern pattern, boolean recursive) throws Exception {
        List<String> files = new ArrayList<>();
        list("", pattern, recursive, files);
        Collections.sort(files);
        return files;
    }

    private void list(String folder, NamePattern pattern, boolean recursive, List<String> files) throws Exception {
        if (Thread.interrupted()) throw new InterruptedException();
        String path = folder.isEmpty() ? root : full(folder);
        if (path.equals(skipped)) return;
        for (ChannelSftp.LsEntry entry : sftp.ls(quote(path))) {
            String name = entry.getFilename();
            if (name.equals(".") || name.equals("..")) continue;
            if (name.contains("/")) throw new IOException("Refused file name: " + name);
            String file = folder.isEmpty() ? name : folder + "/" + name;
            SftpATTRS attributes = entry.getAttrs();
            if (attributes.isDir()) {
                if (recursive) list(file, pattern, true, files);
            } else if (pattern.matches(name) && (attributes.isReg() || attributes.isLink() && pointsToFile(file))) files.add(file);
        }
    }

    private boolean pointsToFile(String link) {
        try { return sftp.stat(quote(full(link))).isReg(); } catch (SftpException broken) { return false; }
    }

    @Override public long size(String file) throws SftpException { return sftp.stat(quote(full(file))).getSize(); }
    @Override public InputStream read(String file) throws SftpException { return sftp.get(quote(full(file))); }
    @Override public void delete(String file) throws SftpException { sftp.rm(quote(full(file))); }

    @Override public void write(String file, InputStream content, Count count) throws Exception {
        String target = full(file), temporary = target + TEMPORARY;
        if (file.contains("/")) createFolders(target.substring(0, target.lastIndexOf('/')));
        try {
            sftp.put(content, quote(temporary), ChannelSftp.OVERWRITE);
            long written = sftp.stat(quote(temporary)).getSize();
            if (written != count.bytes()) throw new IOException("Incomplete upload of " + file + ": " + written + " of " + count.bytes() + " bytes");
            try {
                sftp.rename(quote(temporary), quote(target));
            } catch (SftpException e) { // servers without posix-rename refuse to replace a file
                if (!exists(target)) throw e;
                sftp.rm(quote(target));
                sftp.rename(quote(temporary), quote(target));
            }
        } catch (Exception e) {
            if (!interrupted(e)) try { sftp.rm(quote(temporary)); } catch (SftpException ignored) { /* not created, or connection lost */ }
            throw e;
        }
    }

    private boolean exists(String path) {
        try { sftp.lstat(quote(path)); return true; } catch (SftpException e) { return false; }
    }

    private void createFolders(String path) throws SftpException {
        StringBuilder current = new StringBuilder();
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            String folder = current.append('/').append(part).toString();
            if (folders.add(folder) && !exists(folder)) sftp.mkdir(folder);
        }
    }

    /** JSch reports an interrupt as the cause of its own exceptions. */
    static boolean interrupted(Throwable e) {
        for (int depth = 0; e != null && depth < 10; e = e.getCause(), depth++)
            if (e instanceof InterruptedException || e instanceof InterruptedIOException && !(e instanceof java.net.SocketTimeoutException)) return true;
        return Thread.currentThread().isInterrupted();
    }

    @Override public void close() { sftp.disconnect(); session.disconnect(); }

    private static final class HostKeys implements HostKeyRepository {
        private final String expected;
        private final Trust trust;
        private final HostKeyRepository known;
        private final Consumer<String> log;
        private String refusal;

        HostKeys(String expected, Trust trust, HostKeyRepository known, Consumer<String> log) {
            this.expected = expected; this.trust = trust; this.known = known; this.log = log;
        }

        @Override public int check(String host, byte[] key) {
            String found = fingerprint(key);
            if (expected != null) {
                if (expected.replaceAll("=+$", "").equals(found)) return OK;
                refusal = "The server " + host + " does not have the expected fingerprint. Received: " + found;
                return NOT_INCLUDED;
            }
            int result = trust.knownHosts() == null ? NOT_INCLUDED : known.check(host, key);
            if (result == OK) return OK;
            if (result == NOT_INCLUDED && trust.acceptUnknown()) {
                log.accept("Warning: unknown server accepted, fingerprint " + found);
                return OK;
            }
            refusal = result == CHANGED ? "The key of " + host + " differs from the known_hosts file. Received: " + found
                    : "Unknown server " + host + ". Check its fingerprint with its administrator, then enter it in the task: " + found;
            return result;
        }

        static String fingerprint(byte[] key) {
            try {
                return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(key));
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public void add(HostKey key, UserInfo user) {}
        @Override public void remove(String host, String type) {}
        @Override public void remove(String host, String type, byte[] key) {}
        @Override public String getKnownHostsRepositoryID() { return "Hulotask"; }
        @Override public HostKey[] getHostKey() { return known.getHostKey(); }
        @Override public HostKey[] getHostKey(String host, String type) { return known.getHostKey(host, type); }
    }
}
