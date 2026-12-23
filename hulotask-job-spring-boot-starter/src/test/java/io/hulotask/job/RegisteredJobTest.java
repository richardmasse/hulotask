package io.hulotask.job;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.YearMonth;
import java.util.*;
import org.junit.jupiter.api.Test;

class RegisteredJobTest {
    enum Mode { FAST, FULL }
    record Options(boolean dryRun, List<String> regions) {}

    static class Jobs {
        @HulotaskJob(name = "billing.close-month", description = "Monthly closing", timeoutSeconds = 1800, retries = 2, concurrency = 1)
        public String close(@HulotaskParam(value = "month", description = "Month to close") YearMonth month, @HulotaskParam("mode") Mode mode,
                            @HulotaskParam(value = "limit", defaultValue = "10") int limit, @HulotaskParam("options") Optional<Options> options, JobContext context) {
            context.log("closing {}", month);
            return month + "/" + mode + "/" + limit + "/" + options.map(Options::regions).orElse(List.of());
        }

        @HulotaskJob
        public void ping() { }
    }

    private final JobRegistry registry = JobRegistry.of(HulotaskJobAutoConfiguration.agentMapper(new ObjectMapper()), new Jobs());

    @Test void publishesDescriptorWithJsonSchema() {
        var descriptor = registry.find("billing.close-month").orElseThrow().descriptor();
        assertThat(descriptor.timeoutSeconds()).isEqualTo(1800);
        assertThat(descriptor.retries()).isEqualTo(2);
        assertThat(descriptor.concurrency()).isEqualTo(1);
        @SuppressWarnings("unchecked") var properties = (Map<String, Map<String, Object>>) descriptor.paramsSchema().get("properties");
        assertThat(properties).containsOnlyKeys("month", "mode", "limit", "options");
        assertThat(properties.get("month")).containsEntry("format", "month").containsEntry("description", "Month to close");
        assertThat(properties.get("mode")).containsEntry("enum", List.of("FAST", "FULL"));
        assertThat(properties.get("limit")).containsEntry("type", "integer").containsEntry("default", "10");
        assertThat(properties.get("options")).containsEntry("type", "object");
        assertThat(descriptor.paramsSchema().get("required")).isEqualTo(List.of("month", "mode"));
        assertThat(registry.find("ping")).isPresent();
    }

    static class NamedJobs {
        @HulotaskJob(namespace = "finance", id = "close-month", name = "Clôture mensuelle") public void close() { }
        @HulotaskJob(namespace = "finance") public void ping() { }
    }
    static class NameOnly { @HulotaskJob(name = "Clôture mensuelle") public void close() { } }
    static class BadId { @HulotaskJob(id = "close month") public void close() { } }
    static class BadNamespace { @HulotaskJob(namespace = "Finance", id = "x") public void close() { } }

    @Test void namespaceIdAndDisplayName() {
        JobRegistry named = JobRegistry.of(new ObjectMapper(), new NamedJobs());
        var close = named.find("finance.close-month").orElseThrow().descriptor();
        assertThat(close.namespace()).isEqualTo("finance");
        assertThat(close.label()).isEqualTo("Clôture mensuelle");
        assertThat(named.find("finance.ping").orElseThrow().descriptor().label()).isNull();
        var legacy = registry.find("billing.close-month").orElseThrow().descriptor();
        assertThat(legacy.namespace()).isEqualTo("default");
        assertThat(legacy.label()).isNull();
        var derived = JobRegistry.of(new ObjectMapper(), new NameOnly()).find("cloture-mensuelle").orElseThrow().descriptor();
        assertThat(derived.label()).isEqualTo("Clôture mensuelle");
        assertThatThrownBy(() -> JobRegistry.of(new ObjectMapper(), new BadId())).hasMessageContaining("set id");
        assertThatThrownBy(() -> JobRegistry.of(new ObjectMapper(), new BadNamespace())).hasMessageContaining("invalid namespace");
    }

    @Test void bindsAndConvertsParameters() throws Exception {
        var job = registry.find("billing.close-month").orElseThrow();
        List<String> logs = new ArrayList<>();
        Object result = job.invoke(Map.of("month", "2026-11", "mode", "FULL", "options", Map.of("dryRun", true, "regions", List.of("north"))), context(logs));
        assertThat(result).isEqualTo("2026-11/FULL/10/[north]");
        assertThatThrownBy(() -> job.invoke(Map.of("mode", "FULL"), context(logs))).hasMessageContaining("Missing parameter 'month'");
        assertThatThrownBy(() -> job.invoke(Map.of("month", "November", "mode", "FULL"), context(logs))).hasMessageContaining("cannot convert");
    }

    private JobContext context(List<String> logs) {
        return new JobContext() {
            public String executionId() { return "e"; }
            public String workflowId() { return "w"; }
            public String taskId() { return "t"; }
            public String taskRunId() { return "r"; }
            public int attempt() { return 1; }
            public String item() { return null; }
            public Map<String, String> inputs() { return Map.of(); }
            public void log(String message, Object... args) { logs.add(message); }
            public void progress(int percent) { }
            public boolean isCancelled() { return false; }
        };
    }
}
