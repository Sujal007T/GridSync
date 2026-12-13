package com.gridsync.config;

import com.gridsync.presence.PresenceRedisListener;
import com.gridsync.sheet.SheetRedisListener;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;

@Configuration
public class RedisPubSubConfig {

    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            @Qualifier("listenerAdapter") MessageListenerAdapter listenerAdapter,
            @Qualifier("presenceListenerAdapter") MessageListenerAdapter presenceListenerAdapter) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(listenerAdapter, new PatternTopic("sheet:*"));
        container.addMessageListener(presenceListenerAdapter, new PatternTopic("presence:*"));
        return container;
    }

    @Bean
    public MessageListenerAdapter listenerAdapter(SheetRedisListener receiver) {
        return new MessageListenerAdapter(receiver, "receiveMessage");
    }

    @Bean
    public MessageListenerAdapter presenceListenerAdapter(PresenceRedisListener receiver) {
        return new MessageListenerAdapter(receiver, "receiveMessage");
    }
}
