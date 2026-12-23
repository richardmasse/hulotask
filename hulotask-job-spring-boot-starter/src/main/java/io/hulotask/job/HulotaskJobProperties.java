package io.hulotask.job;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Connection to Hulotask.
 *
 * <pre>
 * hulotask:
 *   agent:
 *     url: https://hulotask.example.com
 *     token: ${HULOTASK_AGENT_TOKEN}
 *     worker-group: billing        # defaults to spring.application.name
 *     max-concurrency: 4
 * </pre>
 */
@ConfigurationProperties("hulotask.agent")
public class HulotaskJobProperties {
    /** Base URL of the orchestrator (the agent API lives under /api/agent/v1). Required. */
    private String url;
    /** Agent token, created in the orchestrator console (Agents page). */
    private String token;
    /** Turns the agent off without removing the dependency. */
    private boolean enabled = true;
    /** Worker group that receives this application's jobs. Defaults to spring.application.name. */
    private String workerGroup;
    /** Jobs this instance runs at the same time. */
    private int maxConcurrency = 4;
    /** How long a poll waits for work on the server (long poll). */
    private Duration pollWait = Duration.ofSeconds(25);
    /** How long running jobs may finish when the application stops. */
    private Duration shutdownTimeout = Duration.ofSeconds(30);
    private Duration connectTimeout = Duration.ofSeconds(5);
    /** How often the job catalog is published again (it is also published at startup). */
    private Duration catalogRefresh = Duration.ofMinutes(5);

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getWorkerGroup() { return workerGroup; }
    public void setWorkerGroup(String workerGroup) { this.workerGroup = workerGroup; }
    public int getMaxConcurrency() { return maxConcurrency; }
    public void setMaxConcurrency(int maxConcurrency) { this.maxConcurrency = maxConcurrency; }
    public Duration getPollWait() { return pollWait; }
    public void setPollWait(Duration pollWait) { this.pollWait = pollWait; }
    public Duration getShutdownTimeout() { return shutdownTimeout; }
    public void setShutdownTimeout(Duration shutdownTimeout) { this.shutdownTimeout = shutdownTimeout; }
    public Duration getConnectTimeout() { return connectTimeout; }
    public void setConnectTimeout(Duration connectTimeout) { this.connectTimeout = connectTimeout; }
    public Duration getCatalogRefresh() { return catalogRefresh; }
    public void setCatalogRefresh(Duration catalogRefresh) { this.catalogRefresh = catalogRefresh; }
}
