package com.example.blp.session;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(BlpSessionProperties.class)
public class BlpSessionKeepaliveConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "blp.session", name = "enabled", havingValue = "true")
    public BlpSessionClient blpSessionClient(BlpSessionProperties properties) {
        return new BlpSessionClient(properties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "blp.session", name = "enabled", havingValue = "true")
    public BlpSessionKeepaliveTask blpSessionKeepaliveTask(BlpSessionClient client) {
        return new BlpSessionKeepaliveTask(client);
    }

    @Bean
    @ConditionalOnProperty(prefix = "blp.session", name = "enabled", havingValue = "true")
    public BlpTickerSearchClient blpTickerSearchClient(BlpSessionProperties properties, BlpSessionClient sessionClient) {
        return new BlpTickerSearchClient(properties, sessionClient);
    }

    @Bean
    @ConditionalOnProperty(prefix = "blp.session", name = "enabled", havingValue = "true")
    public BlpDiscoveryAgentClient blpDiscoveryAgentClient(BlpSessionProperties properties, BlpSessionClient sessionClient) {
        return new BlpDiscoveryAgentClient(properties, sessionClient);
    }

    public static class BlpSessionKeepaliveTask {
        private final BlpSessionClient client;

        public BlpSessionKeepaliveTask(BlpSessionClient client) {
            this.client = client;
        }

        @Scheduled(initialDelayString = "${blp.session.initial-delay-ms:10000}",
                fixedDelayString = "${blp.session.interval-ms:1800000}")
        public void refresh() {
            client.refresh();
        }
    }
}
