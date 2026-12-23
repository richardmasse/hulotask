package io.hulotask.server.engine;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** Wakes up workers waiting for tasks of a worker group, without polling the database. */
@Component
public class Signals {
    private final Map<String, Object> monitors = new ConcurrentHashMap<>();

    public void signal(String group) {
        Object monitor = monitor(group);
        synchronized (monitor) { monitor.notifyAll(); }
    }

    public void await(String group, long millis) throws InterruptedException {
        if (millis <= 0) return;
        Object monitor = monitor(group);
        synchronized (monitor) { monitor.wait(millis); }
    }

    private Object monitor(String group) { return monitors.computeIfAbsent(group, key -> new Object()); }
}
