package io.hulotask.server.agent;

import static io.hulotask.server.TestSupport.*;
import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.job.*;
import io.hulotask.protocol.AgentProtocol;
import io.hulotask.server.engine.Engine;
import io.hulotask.server.execution.Execution;
import io.hulotask.server.execution.ExecutionStatus;
import io.hulotask.server.execution.TaskStatus;
import io.hulotask.server.namespace.Namespace;
import io.hulotask.server.namespace.NamespaceRepository;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.ResourceGrant;
import io.hulotask.server.security.Role;
import io.hulotask.server.workflow.Workflow;
import io.hulotask.server.workflow.WorkflowRepository;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/** A real SDK agent (hulotask-job-spring-boot-starter) talking HTTP to a real server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.datasource.url=jdbc:h2:mem:e2e;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "hulotask.workers=2"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AgentEndToEndTest {
    public record Greeting(String message, int length) {}

    public static class DemoJobs {
        final AtomicInteger flakyCalls = new AtomicInteger();

        @HulotaskJob(name = "demo.greet", description = "Says hello")
        public Greeting greet(@HulotaskParam("name") String name, JobContext context) {
            context.log("Greeting {}", name);
            context.progress(100);
            return new Greeting("Hello " + name, name.length());
        }

        @HulotaskJob(namespace = "jobs-e2e", id = "greet", name = "Accueil – équipe finance")
        public String scoped() { return "from namespace"; }

        @HulotaskJob(name = "demo.fail")
        public void fail() { throw new IllegalStateException("database unavailable"); }

        @HulotaskJob(name = "demo.flaky", retryDelaySeconds = 0)
        public String flaky() {
            if (flakyCalls.incrementAndGet() == 1) throw new IllegalStateException("first call fails");
            return "recovered";
        }

        @HulotaskJob(name = "demo.slow", timeoutSeconds = 60)
        public void slow(JobContext context) throws InterruptedException {
            for (int i = 0; i < 600; i++) { context.checkCancelled(); Thread.sleep(100); }
        }

        @HulotaskJob(name = "demo.forever", timeoutSeconds = 1)
        public void forever() throws InterruptedException { Thread.sleep(60_000); }
    }

    @LocalServerPort int port;
    @Autowired Engine engine;
    @Autowired JobDefinitionRepository jobs;
    @Autowired NamespaceRepository namespaces;
    @Autowired WorkflowRepository workflows;
    final DemoJobs demo = new DemoJobs();
    JobAgent agent;

    private void namespace(String id) {
        Namespace namespace = new Namespace();
        namespace.id = id;
        namespaces.save(namespace);
    }

    @BeforeAll void connect() {
        namespace("jobs-e2e");
        namespace("jobs-other");
        HulotaskJobProperties properties = new HulotaskJobProperties();
        properties.setUrl("http://127.0.0.1:" + port);
        properties.setToken("local-development-agent-token");
        properties.setWorkerGroup("e2e");
        properties.setPollWait(Duration.ofSeconds(5));
        properties.setShutdownTimeout(Duration.ofSeconds(1));
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        agent = new JobAgent(properties, JobRegistry.of(mapper, demo), new OrchestratorClient(properties.getUrl(), properties.getToken(), Duration.ofSeconds(2), mapper), mapper, "e2e-app");
        agent.start();
        await().atMost(Duration.ofSeconds(15)).until(() -> jobs.existsById("demo.greet") && agent.registered());
    }

    @AfterAll void disconnect() { if (agent != null) agent.stop(); }

    private Execution run(String tasks, Map<String, String> inputs) {
        Workflow flow = engine.save("id: e2e-" + UUID.randomUUID() + "\ntasks:\n" + tasks);
        return finished(engine, engine.start(flow.id, inputs, "TEST"));
    }

    @Test void runsJobWithInterpolatedParametersAndStreamsLogs() {
        Execution run = run("  - id: greet\n    type: job\n    job: demo.greet\n    params: {name: '${inputs.who}'}\n", Map.of("who", "World"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        Engine.TaskView task = task(engine, run, "greet");
        assertThat(task.workerGroup()).isEqualTo("e2e");
        assertThat(task.output()).contains("Hello World");
        assertThat(task.logs()).contains("Greeting World", "[progress] 100%");
    }

    @Test void mixesBuiltinTasksAndApplicationJobs() {
        Execution run = run("  - id: prepare\n    type: shell\n    command: echo ready\n"
                + "  - id: greet\n    type: job\n    job: demo.greet\n    params: {name: Ada}\n    dependsOn: [prepare]\n", Map.of());
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "greet").startedAt()).isAfterOrEqualTo(task(engine, run, "prepare").finishedAt());
    }

    @Test void failureIsReportedWithStackTrace() {
        Execution run = run("  - id: boom\n    type: job\n    job: demo.fail\n", Map.of());
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, run, "boom").error()).contains("database unavailable");
        assertThat(task(engine, run, "boom").logs()).contains("IllegalStateException");
    }

    @Test void retriesOnAnotherAttempt() {
        Execution run = run("  - id: flaky\n    type: job\n    job: demo.flaky\n    retries: 1\n", Map.of());
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "flaky").attempt()).isEqualTo(2);
        assertThat(task(engine, run, "flaky").output()).isEqualTo("recovered");
    }

    @Test void cancellationReachesTheJob() {
        Workflow flow = engine.save("id: e2e-cancel-" + UUID.randomUUID() + "\ntasks:\n  - id: slow\n    type: job\n    job: demo.slow\n");
        Execution run = engine.start(flow.id, Map.of(), "TEST");
        await().atMost(Duration.ofSeconds(10)).until(() -> task(engine, run, "slow").status() == TaskStatus.RUNNING);
        engine.cancel(run.id);
        await().atMost(Duration.ofSeconds(10)).until(() -> task(engine, run, "slow").status() == TaskStatus.CANCELLED);
    }

    @Test void jobTimeoutFailsTheTask() {
        Execution run = run("  - id: forever\n    type: job\n    job: demo.forever\n", Map.of());
        assertThat(run.status).isEqualTo(ExecutionStatus.FAILED);
        assertThat(task(engine, run, "forever").error()).contains("exceeded 1 seconds");
    }

    @Test void unknownJobsAndParametersAreRejected() {
        assertThatThrownBy(() -> engine.definitions.parse("id: x\ntasks:\n  - id: a\n    type: job\n    job: demo.missing\n")).hasMessageContaining("Unknown job");
        assertThatThrownBy(() -> engine.definitions.parse("id: x\ntasks:\n  - id: a\n    type: job\n    job: demo.greet\n    params: {nom: x}\n")).hasMessageContaining("Unknown parameter 'nom'");
        assertThatThrownBy(() -> engine.definitions.parse("id: x\ntasks:\n  - id: a\n    type: job\n    job: demo.greet\n")).hasMessageContaining("Missing parameter 'name'");
    }

    @Test void jobsHaveANamespaceAndADisplayName() {
        JobDefinition job = jobs.findById("jobs-e2e.greet").orElseThrow();
        assertThat(job.namespace).isEqualTo("jobs-e2e");
        assertThat(job.label).isEqualTo("Accueil – équipe finance");
        assertThat(jobs.findById("demo.greet").orElseThrow().namespace).isEqualTo("default");

        // Relative reference from the namespace and shared job of the default namespace.
        Workflow local = engine.save("id: local\nnamespace: jobs-e2e\ntasks:\n  - id: own\n    type: job\n    job: greet\n"
                + "  - id: shared\n    type: job\n    job: demo.greet\n    params: {name: Ada}\n");
        Execution run = finished(engine, engine.start(local.id, Map.of(), "TEST"));
        assertThat(run.status).isEqualTo(ExecutionStatus.SUCCESS);
        assertThat(task(engine, run, "own").output()).isEqualTo("from namespace");
        assertThat(task(engine, run, "shared").output()).contains("Hello Ada");

        // Another namespace needs the full key, which makes it a foreign reference (read access is checked on save).
        assertThatThrownBy(() -> engine.definitions.parse("id: x\nnamespace: jobs-other\ntasks:\n  - id: a\n    type: job\n    job: greet\n")).hasMessageContaining("Unknown job");
        String foreign = "id: x\nnamespace: jobs-other\ntasks:\n  - id: a\n    type: job\n    job: jobs-e2e.greet\n  - id: b\n    type: job\n    job: demo.greet\n    params: {name: x}\n";
        engine.definitions.parse(foreign);
        assertThat(engine.definitions.foreignNamespaces(foreign)).containsExactly("jobs-e2e");
    }

    @Test void jobsAreHiddenFromUsersWhoCannotSeeTheirNamespace() {
        AppUser user = new AppUser();
        user.role = Role.READER;
        user.grants = Map.of("jobs-other.*", new ResourceGrant(Role.ADMIN, Role.ADMIN));
        assertThat(Access.canSeeJob(user, jobs.findById("jobs-e2e.greet").orElseThrow())).isFalse();
        assertThat(Access.canSeeJob(user, jobs.findById("demo.greet").orElseThrow())).isTrue();
    }

    @Test void unknownNamespacesAndMismatchedKeysAreRejected() {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        OrchestratorClient client = new OrchestratorClient("http://127.0.0.1:" + port, "local-development-agent-token", Duration.ofSeconds(2), mapper);
        for (var job : List.of(new AgentProtocol.JobDescriptor("missing.job", null, Map.of(), null, null, null, null, "missing", null),
                new AgentProtocol.JobDescriptor("job", null, Map.of(), null, null, null, null, "jobs-other", null)))
            assertThatThrownBy(() -> client.register(new AgentProtocol.RegisterRequest("ns-1", "ns-group", "app", null, null, 1, List.of(job))))
                    .hasMessageContaining("400");
        assertThat(jobs.findByWorkerGroup("ns-group")).isEmpty();
    }

    private static java.net.http.HttpResponse<String> delete(int port, String job) throws Exception {
        return java.net.http.HttpClient.newHttpClient().send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port + "/api/jobs/" + job))
                .header("X-API-Key", "local-development-key").DELETE().build(), java.net.http.HttpResponse.BodyHandlers.ofString());
    }

    @Test void jobsNoLongerPublishedCanBeDeleted() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        OrchestratorClient client = new OrchestratorClient("http://127.0.0.1:" + port, "local-development-agent-token", Duration.ofSeconds(2), mapper);
        var before = new AgentProtocol.JobDescriptor("moved.close", null, Map.of(), null, null, null, null, null, null);
        var after = new AgentProtocol.JobDescriptor("jobs-e2e.moved.close", null, Map.of(), null, null, null, null, "jobs-e2e", null);
        client.register(new AgentProtocol.RegisterRequest("moved-1", "moved", "app", null, null, 1, List.of(before)));
        assertThat(delete(port, "moved.close").statusCode()).isEqualTo(409);

        // The application is restarted with the job in a namespace; another instance still runs the old version.
        client.register(new AgentProtocol.RegisterRequest("moved-2", "moved", "app", null, null, 1, List.of(after)));
        assertThat(delete(port, "moved.close").statusCode()).isEqualTo(409);
        client.deregister(new AgentProtocol.DeregisterRequest("moved-1"));

        Workflow flow = engine.save("id: uses-old-job\ntasks:\n  - id: a\n    type: job\n    job: moved.close\n");
        assertThat(delete(port, "moved.close").body()).contains("uses-old-job");
        workflows.deleteById(flow.id);
        // In the namespace, the same reference means the new job.
        engine.save("id: uses-new-job\nnamespace: jobs-e2e\ntasks:\n  - id: a\n    type: job\n    job: moved.close\n");
        assertThat(delete(port, "moved.close").statusCode()).isEqualTo(204);
        assertThat(jobs.existsById("moved.close")).isFalse();
        assertThat(delete(port, "moved.close").statusCode()).isEqualTo(404);

        assertThat(delete(port, "jobs-e2e.moved.close").statusCode()).isEqualTo(409);
        client.deregister(new AgentProtocol.DeregisterRequest("moved-2"));
        assertThat(delete(port, "jobs-e2e.moved.close").body()).contains("uses-new-job");
        workflows.deleteById("jobs-e2e.uses-new-job");
        assertThat(delete(port, "jobs-e2e.moved.close").statusCode()).isEqualTo(204);
    }

    @Test void anotherGroupCannotHijackAJob() throws Exception {
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        OrchestratorClient client = new OrchestratorClient("http://127.0.0.1:" + port, "local-development-agent-token", Duration.ofSeconds(2), mapper);
        var request = new AgentProtocol.RegisterRequest("intruder-1", "intruder", "intruder", null, null, 1,
                List.of(new AgentProtocol.JobDescriptor("demo.greet", null, Map.of(), null, null, null, null, null, null)));
        assertThatThrownBy(() -> client.register(request)).isInstanceOf(OrchestratorClient.RemoteException.class).hasMessageContaining("409");
        OrchestratorClient anonymous = new OrchestratorClient("http://127.0.0.1:" + port, "wrong-token-wrong-token", Duration.ofSeconds(2), mapper);
        assertThatThrownBy(() -> anonymous.register(request)).hasMessageContaining("401");
    }
}
