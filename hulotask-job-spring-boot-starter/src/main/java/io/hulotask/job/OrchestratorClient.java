package io.hulotask.job;

import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.protocol.AgentProtocol;
import io.hulotask.protocol.AgentProtocol.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;

/** HTTP client of the agent protocol. Stateless and thread-safe. */
public class OrchestratorClient {
    /** The orchestrator answered with an error status. */
    public static class RemoteException extends IOException {
        private final int status;
        public RemoteException(int status, String body) { super("Orchestrator answered " + status + ": " + body); this.status = status; }
        public int status() { return status; }
    }

    private final HttpClient http;
    private final ObjectMapper mapper;
    private final String base;
    private final String token;

    public OrchestratorClient(String url, String token, Duration connectTimeout, ObjectMapper mapper) {
        if (url == null || url.isBlank()) throw new IllegalArgumentException("hulotask.agent.url is required");
        this.base = url.replaceAll("/+$", "") + AgentProtocol.BASE_PATH;
        this.token = token;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
    }

    public RegisterResponse register(RegisterRequest request) throws IOException, InterruptedException {
        return call("/register", request, Duration.ofSeconds(30), mapper.constructType(RegisterResponse.class));
    }

    public List<Assignment> poll(PollRequest request) throws IOException, InterruptedException {
        return call("/poll", request, Duration.ofSeconds(request.waitSeconds() + 15L),
                mapper.getTypeFactory().constructCollectionType(List.class, Assignment.class));
    }

    public HeartbeatResponse heartbeat(HeartbeatRequest request) throws IOException, InterruptedException {
        return call("/heartbeat", request, Duration.ofSeconds(15), mapper.constructType(HeartbeatResponse.class));
    }

    public void log(String taskRunId, LogRequest request) throws IOException, InterruptedException {
        call("/tasks/" + taskRunId + "/logs", request, Duration.ofSeconds(15), null);
    }

    public void complete(String taskRunId, CompleteRequest request) throws IOException, InterruptedException {
        call("/tasks/" + taskRunId + "/complete", request, Duration.ofSeconds(30), null);
    }

    public void deregister(DeregisterRequest request) throws IOException, InterruptedException {
        call("/deregister", request, Duration.ofSeconds(10), null);
    }

    private <T> T call(String path, Object body, Duration timeout, JavaType type) throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .header("Content-Type", "application/json")
                .header(AgentProtocol.VERSION_HEADER, AgentProtocol.VERSION)
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(body)));
        if (token != null && !token.isBlank()) request.header("Authorization", "Bearer " + token);
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() >= 300) throw new RemoteException(response.statusCode(), new String(response.body()));
        if (type == null || response.body().length == 0) return null;
        return mapper.readValue(response.body(), type);
    }
}
