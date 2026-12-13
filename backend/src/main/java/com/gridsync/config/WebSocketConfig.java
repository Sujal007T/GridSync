package com.gridsync.config;

import com.gridsync.observability.MdcChannelInterceptor;
import com.gridsync.observability.TraceContext;
import com.gridsync.observability.WebSocketGracefulShutdownCoordinator;
import com.gridsync.security.JwtAuthInterceptor;
import com.gridsync.security.RateLimitInterceptor;
import com.gridsync.security.SheetAccessInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.Map;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final MdcChannelInterceptor mdcChannelInterceptor;
    private final JwtAuthInterceptor jwtAuthInterceptor;
    private final SheetAccessInterceptor sheetAccessInterceptor;
    private final RateLimitInterceptor rateLimitInterceptor;
    private final WebSocketGracefulShutdownCoordinator shutdownCoordinator;
    private final String[] allowedOrigins;

    public WebSocketConfig(
            MdcChannelInterceptor mdcChannelInterceptor,
            JwtAuthInterceptor jwtAuthInterceptor,
            SheetAccessInterceptor sheetAccessInterceptor,
            RateLimitInterceptor rateLimitInterceptor,
            WebSocketGracefulShutdownCoordinator shutdownCoordinator,
            @Value("${gridsync.cors.allowed-origins:http://localhost:5173,http://localhost,http://127.0.0.1:5173}") String[] allowedOrigins) {
        for (String origin : allowedOrigins) {
            if ("*".equals(origin.trim())) {
                throw new IllegalStateException("Wildcard CORS origin '*' is prohibited on WebSocket endpoints.");
            }
        }
        this.mdcChannelInterceptor = mdcChannelInterceptor;
        this.jwtAuthInterceptor = jwtAuthInterceptor;
        this.sheetAccessInterceptor = sheetAccessInterceptor;
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.shutdownCoordinator = shutdownCoordinator;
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
                .addInterceptors(new HandshakeInterceptor() {
                    @Override
                    public boolean beforeHandshake(
                            ServerHttpRequest request,
                            ServerHttpResponse response,
                            WebSocketHandler wsHandler,
                            Map<String, Object> attributes) {
                        if (shutdownCoordinator.isShuttingDown()) {
                            response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
                            return false;
                        }
                        String headerTrace = request.getHeaders().getFirst(TraceContext.TRACE_HEADER);
                        String traceId = (headerTrace != null && !headerTrace.isBlank())
                                ? headerTrace.trim()
                                : TraceContext.currentOrGenerate();
                        attributes.put(TraceContext.TRACE_ID, traceId);
                        return true;
                    }

                    @Override
                    public void afterHandshake(
                            ServerHttpRequest request,
                            ServerHttpResponse response,
                            WebSocketHandler wsHandler,
                            Exception exception) {}
                })
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(mdcChannelInterceptor, jwtAuthInterceptor, sheetAccessInterceptor, rateLimitInterceptor);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(64 * 1024); // 64KB hard limit
        registration.addDecoratorFactory(shutdownCoordinator);
    }
}
