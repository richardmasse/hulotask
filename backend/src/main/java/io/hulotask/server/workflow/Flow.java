package io.hulotask.server.workflow;

import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import io.hulotask.protocol.Slugs;
import io.hulotask.server.namespace.Namespaces;
import java.io.IOException;
import java.util.*;

/** A workflow definition, as written in YAML. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Flow(String id, String name, String description, Map<String, String> inputs, String cron, Integer concurrency,
                   String workerGroup, String eventWindowStart, String eventWindowEnd, List<Task> tasks,
                   List<String> scheduleIds, String namespace) {

    public static final int MAX_NAME = 120, MAX_DESCRIPTION = 500;

    public Flow { id = idOf(id, name); }

    /** An id left out of the YAML is derived from the name. */
    private static String idOf(String id, String name) {
        if (id != null || name == null) return id;
        String slug = Slugs.of(name);
        return slug.isEmpty() ? null : slug;
    }

    /** Namespace of the workflow ({@code default} when omitted). */
    public String ns() { return Namespaces.normalize(namespace); }

    /** Storage key of the workflow (see {@link Namespaces}). */
    public String key() { return Namespaces.key(namespace, id); }

    public Optional<Task> task(String taskId) {
        return tasks.stream().filter(t -> t.id().equals(taskId)).findFirst();
    }

    /**
     * One node of the graph. Common fields apply to every type; type-specific fields are
     * {@code command} (shell), {@code url/method/headers/body} (http), {@code workflow} (subflow) and
     * {@code job/params} (jobs published by connected applications).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Task(String id, String name, String type, String description, List<Dependency> dependsOn,
                       String command,
                       String url, String method, Map<String, String> headers, String body,
                       String workflow,
                       String job, Map<String, Object> params, String workerGroup,
                       String condition, Integer retries, Integer retryDelaySeconds, Integer timeoutSeconds,
                       Boolean continueOnFailure, List<String> forEach, String startWhen) {

        public Task { id = idOf(id, name); }

        /** How several dependencies combine: {@code all} of the links (default), or {@code any} of them. */
        public static final Set<String> START_MODES = Set.of("all", "any");

        public List<Dependency> dependencyList() { return dependsOn == null ? List.of() : dependsOn; }
        public List<String> dependencies() { return dependencyList().stream().map(Dependency::task).toList(); }
        public int retryCount() { return retries == null ? 0 : retries; }
        public int timeout() { return timeoutSeconds == null ? 300 : timeoutSeconds; }
        public int retryDelay() { return retryDelaySeconds == null ? 1 : retryDelaySeconds; }
        public boolean startsOnAny() { return "any".equals(startWhen); }
        public boolean tolerated() { return Boolean.TRUE.equals(continueOnFailure); }

        /** Returns a copy with resolved values; used when expanding references and job defaults. */
        Task with(String type, String command, String url, String method, Map<String, String> headers, String body,
                  String workflow, String job, Map<String, Object> params, String workerGroup, String condition,
                  Integer retries, Integer retryDelaySeconds, Integer timeoutSeconds, Boolean continueOnFailure,
                  List<String> forEach, String description) {
            return new Task(id, name, type, description, dependsOn, command, url, method, headers, body, workflow, job, params,
                    workerGroup, condition, retries, retryDelaySeconds, timeoutSeconds, continueOnFailure, forEach, startWhen);
        }
    }

    /**
     * A link between two tasks. Written {@code - extract} (runs when extract succeeds) or
     * {@code - {task: extract, when: failure}}; {@code when} is success, failure or always.
     */
    @JsonSerialize(using = Dependency.Writer.class)
    public record Dependency(String task, String when) {
        public static final Set<String> MODES = Set.of("success", "failure", "always");

        @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
        public Dependency(@JsonProperty("task") String task, @JsonProperty("when") String when) {
            this.task = task;
            this.when = when == null ? "success" : when;
        }

        @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
        public static Dependency of(String task) { return new Dependency(task, "success"); }

        static final class Writer extends StdSerializer<Dependency> {
            Writer() { super(Dependency.class); }
            @Override public void serialize(Dependency value, JsonGenerator out, SerializerProvider provider) throws IOException {
                if ("success".equals(value.when())) { out.writeString(value.task()); return; }
                out.writeStartObject();
                out.writeStringField("task", value.task());
                out.writeStringField("when", value.when());
                out.writeEndObject();
            }
        }
    }
}
