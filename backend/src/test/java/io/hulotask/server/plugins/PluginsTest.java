package io.hulotask.server.plugins;

import static io.hulotask.server.TestSupport.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.hulotask.plugin.HulotaskPlugin;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.security.Secrets;
import io.hulotask.server.workflow.DefinitionException;
import io.hulotask.server.workflow.Workflow;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.*;
import org.springframework.test.web.servlet.MockMvc;

/** Compiles real plugin jars and installs them in a running server. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:plugins;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "hulotask.plugins.upload-enabled=true"})
@AutoConfigureMockMvc
class PluginsTest {
    static final Path DIRECTORY = temporary();
    @DynamicPropertySource static void directory(DynamicPropertyRegistry registry) { registry.add("hulotask.plugins.directory", DIRECTORY::toString); }

    @Autowired MockMvc mvc;
    @Autowired Engine engine;
    @Autowired PluginManager plugins;

    private static Path temporary() { try { return Files.createTempDirectory("hulotask-plugins-test-"); } catch (IOException e) { throw new UncheckedIOException(e); } }

    @BeforeEach void empty() throws IOException {
        try (var files = Files.list(DIRECTORY)) { for (Path file : files.toList()) Files.delete(file); }
        plugins.reload();
    }

    /** A plugin of the given type whose execute method has the given body. */
    private static byte[] jar(String type, String body) throws Exception {
        return jar(type, body, "Map.of(\"type\", \"object\", \"required\", List.of(\"name\"), \"properties\", Map.of(\"name\", Map.of(\"type\", \"string\")))");
    }

    private static byte[] jar(String type, String body, String schema) throws Exception {
        Path work = Files.createTempDirectory("hulotask-plugin-src-");
        Path source = work.resolve("Sample.java");
        Files.writeString(source, """
                import io.hulotask.plugin.*;
                import java.util.*;
                public class Sample implements HulotaskPlugin {
                    private Map<String, String> settings = Map.of();
                    public String type() { return %s; }
                    public String label() { return "Sample"; }
                    public void configure(Map<String, String> settings) { this.settings = settings; }
                    public Map<String, Object> schema() {
                        return %s;
                    }
                    public void validate(Map<String, Object> params) { if ("bad".equals(params.get("name"))) throw new IllegalArgumentException("bad name"); }
                    public PluginResult execute(PluginContext context) throws Exception { %s }
                }
                """.formatted(type == null ? "null" : "\"" + type + "\"", schema, body));
        String api = Path.of(HulotaskPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-cp", api, "-d", work.toString(), source.toString())).isZero();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.IMPLEMENTATION_VERSION, "1.2.3");
        try (JarOutputStream jar = new JarOutputStream(bytes, manifest)) {
            jar.putNextEntry(new JarEntry("Sample.class"));
            jar.write(Files.readAllBytes(work.resolve("Sample.class")));
            jar.putNextEntry(new JarEntry("META-INF/services/" + HulotaskPlugin.class.getName()));
            jar.write("Sample".getBytes());
        }
        return bytes.toByteArray();
    }

    private void install(String file, byte[] content) throws Exception {
        Files.write(DIRECTORY.resolve(file), content);
        plugins.reload();
    }

    private Execution run(String yaml) {
        Workflow flow = engine.save("id: plugin-" + UUID.randomUUID() + "\ninputs: {who: Ada}\ntasks:\n" + yaml);
        return finished(engine, engine.start(flow.id, Map.of(), "TEST"));
    }

    private static byte[] jarWithPassword() throws Exception {
        return jar("vault", "return PluginResult.success(String.valueOf(((Map<?, ?>) context.params().get(\"to\")).get(\"password\")));",
                "Map.of(\"type\", \"object\", \"properties\", Map.of(\"name\", Map.of(\"type\", \"string\"), \"to\", Map.of(\"type\", \"object\", \"properties\", Map.of(\"password\", Map.of(\"type\", \"string\", \"x-widget\", \"password\")))))");
    }

    @Test void storesPasswordsEncryptedAndGivesThemInClearToThePlugin() throws Exception {
        install("vault.jar", jarWithPassword());
        for (String written : List.of("s3cret # x", "'s3cret'", "\"s3cret\"", "|-\n          s3cret\n", "12345")) {
            String source = "# héhé 😀 comment\nid: vault\ntasks:\n  - id: t\n    type: vault\n    params:\n      to:\n        password: " + written + "\n      name: kept # why\n";
            Workflow saved = engine.save(source);
            assertThat(saved.yaml).doesNotContain("s3cret").doesNotContain("12345").contains("enc:v1:default:", "# héhé 😀 comment", "name: kept # why");
            assertThat(engine.save(saved.yaml).yaml).isEqualTo(saved.yaml);
            Execution run = finished(engine, engine.start(saved.id, Map.of(), "TEST"));
            assertThat(run.definition).doesNotContain("s3cret");
            assertThat(engine.taskViews(run.id).getFirst().output()).isEqualTo(written.equals("12345") ? "12345" : "s3cret");
        }
    }

    @Test void refusesPasswordsCopiedFromAnotherNamespaceAndNeverDecryptsInputs() throws Exception {
        install("vault.jar", jarWithPassword());
        String task = "tasks:\n  - id: t\n    type: vault\n    params: {to: {password: '%s'}}\n";
        String token = engine.save("id: first\n" + task.formatted("s3cret")).yaml.replaceAll("(?s).*(enc:v1:[^\"']+).*", "$1");
        String foreign = token.replace("enc:v1:default:", "enc:v1:other:");
        assertThatThrownBy(() -> engine.save("id: copy\n" + task.formatted(foreign))).hasMessageContaining("another namespace");
        assertThatThrownBy(() -> engine.save("id: copy\n" + task.formatted(token.substring(0, token.length() - 4) + "AAAA"))).hasMessageContaining("enter it again");
        Workflow dynamic = engine.save("id: dynamic\ninputs: {p: x}\n" + task.formatted("${inputs.p}"));
        assertThat(dynamic.yaml).contains("${inputs.p}");
        Execution run = finished(engine, engine.start(dynamic.id, Map.of("p", token), "TEST"));
        assertThat(engine.taskViews(run.id).getFirst().output()).isEqualTo(token);
    }

    @Test void runsWithParametersSettingsLogsAndOutput() throws Exception {
        Files.writeString(DIRECTORY.resolve("sample.properties"), "greeting=Hello\n");
        install("sample.jar", jar("sample", "context.log(context.namespace() + \"/\" + context.taskId()); return PluginResult.success(settings.get(\"greeting\") + \" \" + context.param(\"name\", \"?\"));"));
        assertThat(plugins.installed()).singleElement().satisfies(p -> { assertThat(p.error()).isNull(); assertThat(p.version()).isEqualTo("1.2.3"); });
        Execution run = run("  - id: hi\n    type: sample\n    params: {name: '${inputs.who}'}\n");
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "hi").output()).isEqualTo("Hello Ada");
        assertThat(task(engine, run, "hi").logs()).contains("default/hi");
    }

    @Test void typeIsDerivedFromTheLabel() throws Exception {
        Files.writeString(DIRECTORY.resolve("sample.properties"), "greeting=Hello\n");
        install("sample.jar", jar(null, "return PluginResult.success(settings.get(\"greeting\"));"));
        assertThat(plugins.plugins()).containsOnlyKeys("sample");
        Execution run = run("  - id: hi\n    type: sample\n    params: {name: x}\n");
        assertThat(task(engine, run, "hi").output()).isEqualTo("Hello");
    }

    @Test void validatesParameters() throws Exception {
        install("sample.jar", jar("sample", "return null;"));
        String start = "id: x\ntasks:\n  - id: a\n    type: sample\n";
        assertThatThrownBy(() -> engine.definitions.parse(start)).hasMessageContaining("Missing parameter 'name'");
        assertThatThrownBy(() -> engine.definitions.parse(start + "    params: {name: x, other: y}\n")).hasMessageContaining("Unknown parameter 'other'");
        assertThatThrownBy(() -> engine.definitions.parse(start + "    params: {name: bad}\n")).isInstanceOf(DefinitionException.class).hasMessage("bad name");
    }

    @Test void failuresTimeoutsAndIsolationFromTheServer() throws Exception {
        install("sample.jar", jar("sample", "if (context.param(\"name\", \"\").equals(\"sleep\")) Thread.sleep(60000); Class.forName(\"org.springframework.context.ApplicationContext\"); return null;"));
        Execution isolated = run("  - id: a\n    type: sample\n    params: {name: x}\n");
        assertThat(isolated.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, isolated, "a").error()).contains("ClassNotFoundException");
        Execution late = run("  - id: a\n    type: sample\n    timeoutSeconds: 1\n    params: {name: sleep}\n");
        assertThat(late.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, late, "a").error()).contains("exceeded 1 seconds");
    }

    @Test void brokenAndConflictingJarsAreReportedWithoutAffectingOthers() throws Exception {
        Files.write(DIRECTORY.resolve("a-broken.jar"), "not a jar".getBytes());
        Files.write(DIRECTORY.resolve("b-shell.jar"), jar("shell", "return null;"));
        install("c-good.jar", jar("sample", "return null;"));
        assertThat(plugins.installed()).extracting(p -> p.error() == null).containsExactly(false, false, true);
        assertThat(plugins.plugins()).containsOnlyKeys("sample");
        Files.writeString(DIRECTORY.resolve("sample.properties"), "password=${HULOTASK_TEST_VARIABLE_THAT_DOES_NOT_EXIST}\n");
        plugins.reload();
        assertThat(plugins.installed().get(2).error()).contains("HULOTASK_TEST_VARIABLE_THAT_DOES_NOT_EXIST");
    }

    @Test void administratorsInstallAndRemoveFromTheConsole() throws Exception {
        String key = "local-development-key";
        mvc.perform(multipart("/api/installed-plugins").file(new MockMultipartFile("file", "../evil.jar", null, jar("sample", "return null;"))).header("X-API-Key", key)).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/installed-plugins").file(new MockMultipartFile("file", "bad.jar", null, "x".getBytes())).header("X-API-Key", key)).andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/installed-plugins").file(new MockMultipartFile("file", "sample.jar", null, jar("sample", "return null;")))
                .header("X-Requested-With", "hulotask-console")).andExpect(status().isUnauthorized());
        mvc.perform(multipart("/api/installed-plugins").file(new MockMultipartFile("file", "sample.jar", null, jar("sample", "return null;"))).header("X-API-Key", key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.plugins[0].types[0].type").value("sample"));
        mvc.perform(get("/api/task-types").header("X-API-Key", key)).andExpect(jsonPath("$.types[?(@.type=='sample')].category").value("plugin"));
        mvc.perform(delete("/api/installed-plugins/sample.jar").header("X-API-Key", key)).andExpect(status().isOk()).andExpect(jsonPath("$.plugins").isEmpty());
        assertThat(DIRECTORY.resolve("sample.jar")).doesNotExist();
    }

    @Test void uploadIsRefusedUnlessEnabled() throws Exception {
        PluginManager closed = new PluginManager(DIRECTORY.toString(), false, new Secrets("a-test-secret-key"));
        assertThatThrownBy(() -> closed.install("sample.jar", new ByteArrayInputStream(new byte[0]))).hasMessageContaining("disabled");
        assertThatThrownBy(() -> closed.uninstall("sample.jar")).hasMessageContaining("disabled");
    }
}
