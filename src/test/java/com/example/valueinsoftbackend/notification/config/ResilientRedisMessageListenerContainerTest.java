package com.example.valueinsoftbackend.notification.config;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.util.backoff.FixedBackOff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResilientRedisMessageListenerContainerTest {

    @Test
    void connectionFailureDoesNotAbortApplicationStartup() throws Exception {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        when(connectionFactory.getConnection())
                .thenThrow(new RedisConnectionFailureException("Redis is unavailable"));

        ResilientRedisMessageListenerContainer container =
                container(connectionFactory);
        try {
            assertThatCode(container::start).doesNotThrowAnyException();
            assertThat(container.isRunning()).isTrue();
        } finally {
            container.stop();
            container.destroy();
        }
    }

    @Test
    void nonConnectionStartupFailureRemainsFatal() throws Exception {
        RedisConnectionFactory connectionFactory = mock(RedisConnectionFactory.class);
        when(connectionFactory.getConnection())
                .thenThrow(new IllegalStateException("Invalid listener configuration"));

        ResilientRedisMessageListenerContainer container =
                container(connectionFactory);
        try {
            assertThatThrownBy(container::start)
                    .hasRootCauseMessage("Invalid listener configuration");
        } finally {
            container.stop();
            container.destroy();
        }
    }

    private static ResilientRedisMessageListenerContainer container(
            RedisConnectionFactory connectionFactory) {
        ResilientRedisMessageListenerContainer container =
                new ResilientRedisMessageListenerContainer("Test");
        container.setConnectionFactory(connectionFactory);
        container.setRecoveryBackoff(new FixedBackOff(0, 0));
        container.addMessageListener(
                (message, pattern) -> {
                    // No-op: only startup behavior is under test.
                },
                new ChannelTopic("test:notifications"));
        container.afterPropertiesSet();
        return container;
    }
}
