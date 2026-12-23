package io.hulotask.server.engine;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.hulotask.server.security.Access;
import io.hulotask.server.security.AppUser;
import io.hulotask.server.security.Role;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.*;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Pushes engine events to the console over Server-Sent Events, filtered by each subscriber's
 * permissions. Log chunks are only sent to subscribers watching that execution.
 */
@Component
public class EventBus {
    public record Event(String kind, String workflowId, String executionId, String taskRunId, String taskId,
                        String status, Integer attempt, String chunk) {
        public static Event execution(String workflowId, String executionId, String status) {
            return new Event("execution", workflowId, executionId, null, null, status, null, null);
        }
        public static Event task(String workflowId, String executionId, String taskRunId, String taskId, String status, int attempt) {
            return new Event("task", workflowId, executionId, taskRunId, taskId, status, attempt, null);
        }
        public static Event log(String workflowId, String executionId, String taskRunId, int attempt, String chunk) {
            return new Event("log", workflowId, executionId, taskRunId, null, null, attempt, chunk);
        }
        public static Event global(String kind, String id) { return new Event(kind, id, null, null, null, null, null, null); }
    }

    private record Subscriber(SseEmitter emitter, AppUser user, String executionId) {}

    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final ExecutorService sender = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("sse-").factory());
    private final ObjectMapper json;

    public EventBus(ObjectMapper json) { this.json = json; }

    public SseEmitter subscribe(AppUser user, String executionId) {
        SseEmitter emitter = new SseEmitter(SUBSCRIPTION_TIMEOUT_MS);
        Subscriber subscriber = new Subscriber(emitter, user, executionId);
        subscribers.add(subscriber);
        Runnable remove = () -> subscribers.remove(subscriber);
        emitter.onCompletion(remove);
        emitter.onTimeout(remove);
        emitter.onError(error -> remove.run());
        sender.execute(() -> send(subscriber, SseEmitter.event().name("ready").data("{}", MediaType.APPLICATION_JSON)));
        return emitter;
    }

    private static final long SUBSCRIPTION_TIMEOUT_MS = 30 * 60 * 1000L;

    public void publish(Event event) {
        if (subscribers.isEmpty()) return;
        sender.execute(() -> {
            String data;
            try { data = json.writeValueAsString(event); } catch (Exception e) { return; }
            for (Subscriber subscriber : subscribers) {
                if (!visible(subscriber, event)) continue;
                send(subscriber, SseEmitter.event().name(event.kind()).data(data, MediaType.APPLICATION_JSON));
            }
        });
    }

    private boolean visible(Subscriber subscriber, Event event) {
        if ("log".equals(event.kind()) && !event.executionId().equals(subscriber.executionId())) return false;
        if (event.workflowId() == null || event.executionId() == null) return true;
        return Access.allows(subscriber.user(), event.workflowId(), true, Role.READER);
    }

    private void send(Subscriber subscriber, SseEmitter.SseEventBuilder event) {
        try {
            subscriber.emitter().send(event);
        } catch (IOException | IllegalStateException e) {
            subscribers.remove(subscriber);
        }
    }

    /** Keeps idle connections open through proxies. */
    @Scheduled(fixedDelay = 20000)
    public void keepAlive() {
        if (subscribers.isEmpty()) return;
        sender.execute(() -> subscribers.forEach(s -> send(s, SseEmitter.event().comment("keep-alive"))));
    }

    @PreDestroy void shutdown() {
        subscribers.forEach(s -> s.emitter().complete());
        sender.shutdownNow();
    }
}
