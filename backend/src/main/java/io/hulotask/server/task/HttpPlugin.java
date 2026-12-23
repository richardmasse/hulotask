package io.hulotask.server.task;

import io.hulotask.server.workflow.DefinitionException;
import io.hulotask.server.workflow.Flow;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

@Component
public class HttpPlugin implements TaskPlugin {
    private static final int MAX_BODY = 90000;
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD");
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();

    @Override public String type() { return "http"; }
    @Override public String label() { return "HTTP"; }
    @Override public String description() { return "Sends an HTTP request. Any non-2xx response fails the task."; }
    @Override public Map<String, Object> schema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("url", Map.of("type", "string", "title", "URL", "format", "uri"));
        properties.put("method", Map.of("type", "string", "title", "Méthode", "enum", List.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD"), "default", "GET"));
        properties.put("headers", Map.of("type", "object", "title", "En-têtes", "additionalProperties", Map.of("type", "string")));
        properties.put("body", Map.of("type", "string", "title", "Corps", "x-widget", "code"));
        return Map.of("type", "object", "required", List.of("url"), "properties", properties);
    }
    @Override public void validate(Flow.Task task) {
        if (task.url() == null || !task.url().matches("https?://.+")) throw new DefinitionException(task.id(), "HTTP task requires http(s) URL");
        if (task.method() != null && !METHODS.contains(task.method())) throw new DefinitionException(task.id(), "HTTP method must be one of " + METHODS);
        if (task.headers() != null && (task.headers().size() > 50 || task.headers().keySet().stream().anyMatch(k -> k == null || !k.matches("[A-Za-z0-9-]{1,100}"))))
            throw new DefinitionException(task.id(), "Up to 50 HTTP headers with valid names");
    }

    @Override
    public Result execute(Flow.Task task, Map<String, String> inputs, Consumer<String> log) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(task.url())).timeout(Duration.ofSeconds(task.timeout()))
                .method(task.method() == null ? "GET" : task.method(),
                        task.body() == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(task.body()));
        if (task.headers() != null) task.headers().forEach(builder::header);
        var pending = client.sendAsync(builder.build(), info -> new BoundedBody());
        HttpResponse<String> response;
        try { response = pending.get(task.timeout(), TimeUnit.SECONDS); }
        finally { if (!pending.isDone()) pending.cancel(true); }
        String body = response.body();
        log.accept("HTTP " + response.statusCode() + "\n" + body);
        return new Result(response.statusCode() >= 200 && response.statusCode() < 300 ? 0 : response.statusCode(), body);
    }

    private static class BoundedBody implements HttpResponse.BodySubscriber<String> {
        private final CompletableFuture<String> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private java.util.concurrent.Flow.Subscription subscription;
        public CompletionStage<String> getBody() { return body; }
        public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) { this.subscription = subscription; subscription.request(1); }
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                int count = Math.min(buffer.remaining(), MAX_BODY - bytes.size());
                byte[] chunk = new byte[count];
                buffer.get(chunk);
                bytes.writeBytes(chunk);
                if (bytes.size() >= MAX_BODY) { subscription.cancel(); onComplete(); return; }
            }
            subscription.request(1);
        }
        public void onError(Throwable error) { body.completeExceptionally(error); }
        public void onComplete() { body.complete(bytes.toString(StandardCharsets.UTF_8)); }
    }
}
