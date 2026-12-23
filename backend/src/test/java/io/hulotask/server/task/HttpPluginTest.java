package io.hulotask.server.task;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.sun.net.httpserver.HttpServer;
import io.hulotask.server.workflow.Flow;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

class HttpPluginTest {
    @Test void capturesStatusAndBoundsLargeBodies() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/large", exchange -> { byte[] body = "x".repeat(150000).getBytes(); exchange.sendResponseHeaders(200, body.length); try (var out = exchange.getResponseBody()) { out.write(body); } catch (java.io.IOException ignored) { } });
        server.createContext("/error", exchange -> { byte[] body = "failed".getBytes(); exchange.sendResponseHeaders(503, body.length); try (var out = exchange.getResponseBody()) { out.write(body); } });
        server.createContext("/headers", exchange -> { byte[] body = String.valueOf(exchange.getRequestHeaders().getFirst("X-Trace")).getBytes(); exchange.sendResponseHeaders(200, body.length); try (var out = exchange.getResponseBody()) { out.write(body); } });
        server.start();
        try {
            var plugin = new HttpPlugin();
            var large = plugin.execute(task(server, "/large", 5, ""), Map.of(), s -> { });
            assertThat(large.exitCode()).isZero();
            assertThat(large.output()).hasSize(90000);
            var error = plugin.execute(task(server, "/error", 5, ""), Map.of(), s -> { });
            assertThat(error.exitCode()).isEqualTo(503);
            assertThat(error.output()).isEqualTo("failed");
            var headers = plugin.execute(task(server, "/headers", 5, "\nheaders: {X-Trace: abc}"), Map.of(), s -> { });
            assertThat(headers.output()).isEqualTo("abc");
        } finally { server.stop(0); }
    }

    @Test void timeoutIncludesBodyStreaming() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService pool = Executors.newCachedThreadPool();
        server.setExecutor(pool);
        server.createContext("/slow", exchange -> { exchange.sendResponseHeaders(200, 10); try (var out = exchange.getResponseBody()) { out.write('a'); out.flush(); try { Thread.sleep(5000); } catch (InterruptedException ignored) { } } catch (java.io.IOException ignored) { } });
        server.start();
        try {
            assertThatThrownBy(() -> new HttpPlugin().execute(task(server, "/slow", 1, ""), Map.of(), s -> { })).isInstanceOf(TimeoutException.class);
        } finally { server.stop(0); pool.shutdownNow(); }
    }

    @Test void validationRejectsBadMethodAndUrl() {
        var plugin = new HttpPlugin();
        assertThatThrownBy(() -> plugin.validate(parse("id: r\ntype: http\nurl: ftp://x\n"))).hasMessageContaining("URL");
        assertThatThrownBy(() -> plugin.validate(parse("id: r\ntype: http\nurl: https://x\nmethod: BREW\n"))).hasMessageContaining("method");
    }

    private Flow.Task task(HttpServer server, String path, int timeout, String extra) throws Exception {
        return parse("id: request\ntype: http\nurl: http://127.0.0.1:" + server.getAddress().getPort() + path + "\ntimeoutSeconds: " + timeout + extra + "\n");
    }

    private Flow.Task parse(String yaml) throws Exception { return new ObjectMapper(new YAMLFactory()).readValue(yaml, Flow.Task.class); }
}
