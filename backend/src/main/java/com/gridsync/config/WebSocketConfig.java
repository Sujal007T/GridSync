package com.gridsync.config;

import com.gridsync.security.JwtAuthInterceptor;
import com.gridsync.security.RateLimitInterceptor;
import com.gridsync.security.SheetAccessInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final JwtAuthInterceptor jwtAuthInterceptor;
    private final SheetAccessInterceptor sheetAccessInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;
    private final String[] allowedOrigins;

    public WebSocketConfig(
            JwtAuthInterceptor jwtAuthInterceptor,
            SheetAccessInterceptor sheetAccessInterceptor,
            RateLimitInterceptor rateLimitInterceptor,
            @Value("${gridsync.cors.allowed-origins:http://localhost:5173,http://localhost,http://127.0.0.1:5173}") String[] allowedOrigins) {
        for (String origin : allowedOrigins) {
            if ("*".equals(origin.trim())) {
                throw new IllegalStateException("Wildcard CORS origin '*' is prohibited on WebSocket endpoints.");
            }
        }
        this.jwtAuthInterceptor = jwtAuthInterceptor;
        this.sheetAccessInterceptor = sheetAccessInterceptor;
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.allowedOrigins = allowedOrigins;
    }

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws-grid")
                .setAllowedOrigins(allowedOrigins)
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(jwtAuthInterceptor, sheetAccessInterceptor, rateLimitInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(64 * 1024); // 64KB hard limit
    }
}
