package com.gridsync.observability;

import com.gridsync.presence.PresenceSessionRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates graceful WebSocket draining before Spring tears down Tomcat, the STOMP broker,
 * or RedisConnectionFactory:
 *  1. Rejects new WebSocket handshakes and flips ReadinessState to REFUSING_TRAFFIC (/ready -> 503).
 *  2. Closes all active WebSocket sessions with CloseStatus.GOING_AWAY so SubProtocolWebSocketHandler
 *     fires SessionDisconnectEvent for each session while PresenceDisconnectListener + Redis are still up.
 *  3. Waits up to DRAIN_TIMEOUT_MS for active sessions and presence registrations to finish draining.
 */
@Component
public class WebSocketGracefulShutdownCoordinator implements WebSocketHandlerDecoratorFactory, SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(WebSocketGracefulShutdownCoordinator.class);
    private static final long DRAIN_TIMEOUT_MS = 3_000;

    private final ConcurrentHashMap<String, WebSocketSession> activeSessions = new ConcurrentHashMap<>();
    private final PresenceSessionRegistry presenceSessionRegistry;
    private final ApplicationEventPublisher eventPublisher;

    private volatile boolean running = false;
    private volatile boolean shuttingDown = false;

    public WebSocketGracefulShutdownCoordinator(
            PresenceSessionRegistry presenceSessionRegistry,
            ApplicationEventPublisher eventPublisher) {
        this.presenceSessionRegistry = presenceSessionRegistry;
        this.eventPublisher = eventPublisher;
    }

    public boolean isShuttingDown() {
        return shuttingDown;
    }

    @Override
    public WebSocketHandler decorate(WebSocketHandler handler) {
        return new WebSocketHandlerDecorator(handler) {
            @Override
            public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                if (shuttingDown) {
                    session.close(CloseStatus.GOING_AWAY);
                    return;
                }
                activeSessions.put(session.getId(), session);
                super.afterConnectionEstablished(session);
            }

            @Override
            public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) throws Exception {
                activeSessions.remove(session.getId());
                super.afterConnectionClosed(session, closeStatus);
            }
        };
    }

    @Override
    public void start() {
        shuttingDown = false;
        running = true;
    }

    @Override
    public void stop() {
        shuttingDown = true;
        AvailabilityChangeEvent.publish(eventPublisher, this, ReadinessState.REFUSING_TRAFFIC);

        List<WebSocketSession> snapshot = List.copyOf(activeSessions.values());
        if (!snapshot.isEmpty()) {
            log.info("Graceful WebSocket shutdown initiated: draining {} active sessions", snapshot.size());
            for (WebSocketSession session : snapshot) {
                if (session.isOpen()) {
                    try {
                        session.close(CloseStatus.GOING_AWAY);
                    } catch (Exception e) {
                        log.debug("Failed closing WebSocket session {} during drain", session.getId(), e);
                    }
                }
            }

            long deadline = System.currentTimeMillis() + DRAIN_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline
                    && (!activeSessions.isEmpty() || !presenceSessionRegistry.isEmpty())) {
                try {
                    Thread.sleep(25);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            log.info("Graceful WebSocket drain complete (remainingSessions={}, presencePending={})",
                    activeSessions.size(), !presenceSessionRegistry.isEmpty());
        }

        running = false;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        // Stop BEFORE SubProtocolWebSocketHandler, SimpleBrokerMessageHandler, Tomcat, and RedisConnectionFactory
        return Integer.MAX_VALUE;
    }
}
