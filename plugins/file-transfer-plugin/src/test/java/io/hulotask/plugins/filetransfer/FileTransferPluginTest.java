package io.hulotask.plugins.filetransfer;

import static org.assertj.core.api.Assertions.*;

import io.hulotask.plugin.*;
import java.nio.file.*;
import java.security.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.common.file.virtualfs.VirtualFileSystemFactory;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Transfers through a real SFTP server, started in the test. */
class FileTransferPluginTest {
    private static SshServer server;
    private static KeyPair clientKey;
    private static String fingerprint;
    @TempDir static Path keys;
    @TempDir Path local, remote;
    private final FileTransferPlugin plugin = new FileTransferPlugin();
    private final List<String> logs = new ArrayList<>();

    @BeforeAll static void start() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair host = generator.generateKeyPair();
        clientKey = generator.generateKeyPair();
        fingerprint = KeyUtils.getFingerPrint(host.getPublic());
        Files.writeString(keys.resolve("id"), "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(clientKey.getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n");
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setKeyPairProvider(KeyPairProvider.wrap(host));
        server.setPasswordAuthenticator((user, password, session) -> user.equals("ada") && password.equals("s3cret "));
        server.setPublickeyAuthenticator((user, key, session) -> user.equals("ada") && KeyUtils.compareKeys(key, clientKey.getPublic()));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        server.start();
    }
    @AfterAll static void stop() throws Exception { server.stop(true); }
    @BeforeEach void root() { server.setFileSystemFactory(new VirtualFileSystemFactory(remote)); }

    private Map<String, Object> file(Path path, Object... more) {
        return side(new HashMap<>(Map.of("type", "file", "path", path.toString())), more);
    }
    private Map<String, Object> sftp(String path, Object... more) {
        return side(new HashMap<>(Map.of("type", "sftp", "path", path, "host", "127.0.0.1", "port", server.getPort(), "auth", "login",
                "username", "ada", "password", "s3cret ", "fingerprint", fingerprint)), more);
    }
    private static Map<String, Object> side(Map<String, Object> side, Object... more) {
        for (int i = 0; i < more.length; i += 2)
            if (more[i + 1] == null) side.remove(more[i]); else side.put((String) more[i], more[i + 1]);
        return side;
    }
    private static void put(Path root, String... files) throws Exception {
        for (String file : files) {
            Files.createDirectories(root.resolve(file).getParent());
            Files.writeString(root.resolve(file), "content of " + file);
        }
    }
    private static List<String> tree(Path root) throws Exception {
        try (var files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).map(f -> root.relativize(f).toString().replace('\\', '/')).sorted().toList();
        }
    }

    private PluginResult run(Map<String, Object> source, Map<String, Object> destination) throws Exception {
        Map<String, Object> params = Map.of("source", source, "destination", destination);
        plugin.validate(params);
        return plugin.execute(new PluginContext() {
            @Override public Map<String, Object> params() { return params; }
            @Override public Map<String, String> inputs() { return Map.of(); }
            @Override public String namespace() { return "default"; }
            @Override public String workflowId() { return "w"; }
            @Override public String executionId() { return "e"; }
            @Override public String taskId() { return "t"; }
            @Override public int attempt() { return 1; }
            @Override public int timeoutSeconds() { return 60; }
            @Override public void log(String line) { logs.add(line); }
        });
    }

    @Test void sendsMatchingFilesAndReplacesExistingOnes() throws Exception {
        put(local, "a.txt", "b.csv", "sub/c.txt");
        put(remote, "in/a.txt");
        Files.writeString(remote.resolve("in/a.txt"), "an older and longer content than the new one");
        assertThat(run(file(local, "pattern", "*.txt"), sftp("/in")).output()).startsWith("1 file(s)");
        assertThat(tree(remote)).containsExactly("in/a.txt");
        assertThat(remote.resolve("in/a.txt")).hasContent("content of a.txt");
        assertThat(tree(local)).hasSize(3);
        assertThat(logs.toString()).doesNotContain("s3cret");
    }

    @Test void receivesRecursivelyAndDeletesTheSource() throws Exception {
        put(remote, "out/a.txt", "out/x/y/b.txt", "out/x/c.csv");
        run(sftp("/out", "pattern", "*.txt", "recursive", true, "delete", true), file(local.resolve("new/folder")));
        assertThat(tree(local)).containsExactly("new/folder/a.txt", "new/folder/x/y/b.txt");
        assertThat(tree(remote)).containsExactly("out/x/c.csv");
    }

    @Test void movesSourceFilesToADatedBackupThatIsNeverSentAgain() throws Exception {
        String day = "backup/" + LocalDate.now().format(DateTimeFormatter.ofPattern("yyyy/MM/dd"));
        put(local, "a.txt", "sub/b.txt");
        run(file(local, "recursive", true, "backup", true), sftp("/in"));
        assertThat(tree(local)).containsExactly(day + "/a.txt", day + "/sub/b.txt");
        assertThat(tree(remote)).containsExactly("in/a.txt", "in/sub/b.txt");
        put(local, "a.txt");
        assertThat(run(file(local, "recursive", true, "backup", true), sftp("/in")).output()).startsWith("1 file(s)");
        assertThat(tree(local)).containsExactly(day + "/a.txt", day + "/a.txt.1", day + "/sub/b.txt");
    }

    @Test void connectsWithACertificate() throws Exception {
        put(remote, "a.txt");
        run(sftp("/", "auth", "certificate", "password", null, "certificate", keys.resolve("id").toString()), file(local));
        assertThat(tree(local)).containsExactly("a.txt");
    }

    @Test void copiesBetweenServersAndBetweenFolders() throws Exception {
        put(remote, "a/1.txt");
        run(sftp("/a"), sftp("/b/c"));
        assertThat(tree(remote)).containsExactly("a/1.txt", "b/c/1.txt");
        put(local, "1.txt", "out/old.txt");
        run(file(local, "recursive", true), file(local.resolve("out")));
        assertThat(tree(local)).containsExactly("1.txt", "out/1.txt", "out/old.txt");
        assertThatThrownBy(() -> run(file(local, "delete", true), file(local))).hasMessageContaining("same folder");
        assertThatThrownBy(() -> run(sftp("/a", "delete", true), sftp("/b/../a"))).hasMessageContaining("same folder");
        assertThat(tree(remote)).contains("a/1.txt");
    }

    @Test void refusesUnknownServersAndWrongPasswordsAndKeepsTheSource() throws Exception {
        put(local, "a.txt");
        assertThatThrownBy(() -> run(file(local, "delete", true), sftp("/in", "fingerprint", null)))
                .hasMessageContaining("Unknown server").hasMessageContaining(fingerprint);
        assertThatThrownBy(() -> run(file(local, "delete", true), sftp("/in", "fingerprint", "SHA256:other"))).hasMessageContaining("expected fingerprint");
        assertThatThrownBy(() -> run(file(local, "delete", true), sftp("/in", "password", "wr0ng")))
                .hasMessageContaining("Auth").hasMessageNotContaining("wr0ng");
        assertThat(tree(local)).containsExactly("a.txt");
        plugin.configure(Map.of("accept-unknown-hosts", "true"));
        run(file(local), sftp("/in", "fingerprint", null));
        assertThat(logs.toString()).contains("unknown server accepted");
        assertThatThrownBy(() -> plugin.configure(Map.of("knownhosts", "x"))).hasMessageContaining("Unknown setting");
    }

    @Test void stopsWhenInterrupted() throws Exception {
        Files.write(local.resolve("big.bin"), new byte[80_000_000]);
        Thread task = Thread.currentThread();
        Thread stopper = Thread.ofPlatform().start(() -> {
            try { while (!Files.exists(remote.resolve("big.bin.hulotask-part"))) Thread.sleep(2); } catch (InterruptedException e) { return; }
            task.interrupt();
        });
        assertThatThrownBy(() -> run(file(local, "delete", true), sftp("/"))).isInstanceOf(InterruptedException.class);
        stopper.join();
        assertThat(Files.exists(local.resolve("big.bin"))).isTrue();
        assertThat(Files.exists(remote.resolve("big.bin"))).isFalse();
    }

    @Test void checksTheForm() {
        Map<String, Object> ok = file(local);
        assertThatThrownBy(() -> plugin.validate(Map.of("source", ok))).hasMessageContaining("destination");
        assertThatThrownBy(() -> plugin.validate(Map.of("source", ok, "destination", sftp("/", "host", null)))).hasMessageContaining("destination: host");
        assertThatThrownBy(() -> plugin.validate(Map.of("source", ok, "destination", sftp("/", "auth", "certificate")))).hasMessageContaining("certificate");
        assertThatThrownBy(() -> plugin.validate(Map.of("source", file(local, "delete", true, "backup", true), "destination", ok))).hasMessageContaining("either");
        assertThatThrownBy(() -> plugin.validate(Map.of("source", file(local, "pattern", "a/*.txt"), "destination", ok))).hasMessageContaining("pattern");
        plugin.validate(Map.of("source", file(local, "pattern", "${inputs.p}"), "destination", sftp("${inputs.d}", "type", "${inputs.t}", "host", null)));
        assertThat(NamePattern.of("*.txt; r?.csv").matches("r1.csv")).isTrue();
        assertThat(NamePattern.of("*.txt").matches("atxt")).isFalse();
        assertThat(SftpEndpoint.quote("a*b\\?")).isEqualTo("a\\*b\\\\\\?");
    }
}
