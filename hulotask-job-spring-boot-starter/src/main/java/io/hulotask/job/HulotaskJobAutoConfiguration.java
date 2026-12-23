package io.hulotask.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Activated by {@code hulotask.agent.url}. Registers the job registry, the HTTP client and the agent;
 * adds a {@code hulotaskAgent} health indicator when Actuator is present.
 */
@AutoConfiguration
@ConditionalOnProperty(prefix = "hulotask.agent", name = "url")
@EnableConfigurationProperties(HulotaskJobProperties.class)
public class HulotaskJobAutoConfiguration {

    /** Jackson mapper of the agent: independent of the application's mapper settings, java.time aware. */
    static ObjectMapper agentMapper(ObjectMapper application) {
        ObjectMapper mapper = application == null ? new ObjectMapper() : application.copy();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return mapper;
    }

    @Bean
    @ConditionalOnMissingBean
    public static JobRegistry hulotaskJobRegistry(ConfigurableListableBeanFactory beans, ObjectProvider<ObjectMapper> mapper) {
        return new JobRegistry(beans, agentMapper(mapper.getIfAvailable()));
    }

    @Bean
    @ConditionalOnMissingBean
    public OrchestratorClient hulotaskOrchestratorClient(HulotaskJobProperties properties, ObjectProvider<ObjectMapper> mapper) {
        return new OrchestratorClient(properties.getUrl(), properties.getToken(), properties.getConnectTimeout(), agentMapper(mapper.getIfAvailable()));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "hulotask.agent", name = "enabled", matchIfMissing = true)
    public JobAgent hulotaskJobAgent(HulotaskJobProperties properties, JobRegistry registry, OrchestratorClient client,
                               ObjectProvider<ObjectMapper> mapper, Environment environment) {
        return new JobAgent(properties, registry, client, agentMapper(mapper.getIfAvailable()), environment.getProperty("spring.application.name"));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(HealthIndicator.class)
    @ConditionalOnProperty(prefix = "hulotask.agent", name = "enabled", matchIfMissing = true)
    static class HealthConfiguration {
        @Bean(name = "hulotaskAgentHealthIndicator")
        HealthIndicator hulotaskAgentHealthIndicator(JobAgent agent) {
            return () -> {
                Map<String, Object> details = new LinkedHashMap<>();
                details.put("instanceId", agent.instanceId());
                details.put("workerGroup", agent.workerGroup());
                details.put("runningJobs", agent.runningJobs());
                details.put("lastContact", agent.lastContact());
                if (agent.lastError() != null) details.put("lastError", agent.lastError());
                return (agent.registered() && agent.lastError() == null ? Health.up() : Health.down()).withDetails(details).build();
            };
        }
    }
}
