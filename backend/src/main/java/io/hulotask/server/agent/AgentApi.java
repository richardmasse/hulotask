package io.hulotask.server.agent;

import io.hulotask.protocol.AgentProtocol;
import io.hulotask.protocol.AgentProtocol.*;
import io.hulotask.server.engine.Coordinator;
import io.hulotask.server.engine.Signals;
import io.hulotask.server.engine.TaskQueue;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * The agent protocol (see {@link AgentProtocol}). Authenticated by agent token in {@code ApiKeyFilter}.
 * Polling is a long poll: the request waits up to {@code waitSeconds} for work, on a virtual thread.
 */
@RestController
@RequestMapping(AgentProtocol.BASE_PATH)
public class AgentApi {
    static final int LEASE_SECONDS = 60;
    static final int HEARTBEAT_SECONDS = 10;
    static final int MAX_POLL_SECONDS = 30;

    private final AgentRegistry registry;
    private final TaskQueue queue;
    private final Coordinator coordinator;
    private final Signals signals;

    public AgentApi(AgentRegistry registry, TaskQueue queue, Coordinator coordinator, Signals signals) {
        this.registry = registry; this.queue = queue; this.coordinator = coordinator; this.signals = signals;
    }

    @PostMapping("/register")
    public RegisterResponse register(@RequestBody RegisterRequest request) {
        registry.register(request);
        return new RegisterResponse(HEARTBEAT_SECONDS, LEASE_SECONDS, MAX_POLL_SECONDS);
    }

    @PostMapping("/poll")
    public List<Assignment> poll(@RequestBody PollRequest request) throws InterruptedException {
        if (request.instanceId() == null || request.workerGroup() == null || request.workerGroup().startsWith("__") || request.workerGroup().equals(Coordinator.BUILTIN_GROUP))
            throw new IllegalArgumentException("instanceId and a valid workerGroup are required");
        int max = Math.max(0, Math.min(request.max(), 64));
        long deadline = System.currentTimeMillis() + Math.max(0, Math.min(request.waitSeconds(), MAX_POLL_SECONDS)) * 1000L;
        registry.touch(request.instanceId());
        while (true) {
            List<TaskQueue.Claim> claims = queue.claim(request.workerGroup(), request.instanceId(), max, LEASE_SECONDS);
            long remaining = deadline - System.currentTimeMillis();
            if (!claims.isEmpty() || remaining <= 0 || max == 0) return claims.stream().map(TaskQueue.Claim::assignment).toList();
            signals.await(request.workerGroup(), Math.min(remaining, 1000));
        }
    }

    @PostMapping("/heartbeat")
    public HeartbeatResponse heartbeat(@RequestBody HeartbeatRequest request) {
        if (request.instanceId() == null) throw new IllegalArgumentException("instanceId is required");
        registry.touch(request.instanceId());
        List<String> running = request.running() == null ? List.of() : request.running().stream().limit(1024).toList();
        return new HeartbeatResponse(queue.heartbeat(request.instanceId(), running, LEASE_SECONDS));
    }

    @PostMapping("/tasks/{taskRunId}/logs")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logs(@PathVariable String taskRunId, @RequestBody LogRequest request) {
        queue.appendLog(taskRunId, request.attempt(), request.chunk());
    }

    @PostMapping("/tasks/{taskRunId}/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(@PathVariable String taskRunId, @RequestBody CompleteRequest request) {
        if (request.outcome() == null) throw new IllegalArgumentException("outcome is required");
        coordinator.complete(taskRunId, request.instanceId(), request.attempt(), request.iteration(), request.outcome(),
                request.exitCode(), request.output(), request.error());
        queue.release(taskRunId);
    }

    @PostMapping("/deregister")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deregister(@RequestBody DeregisterRequest request) {
        if (request.instanceId() != null) registry.deregister(request.instanceId());
    }
}
