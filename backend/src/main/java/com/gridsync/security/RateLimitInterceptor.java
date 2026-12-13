package com.gridsync.security;

import com.gridsync.observability.TraceContext;
import io.github.bucket4j.Bucket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Per-connection / per-user Bucket4j token-bucket rate limiter on STOMP SEND channels:
 *  - /app/sheet/{sheetId}/op (strict limit protecting op_log & Redis op fan-out)
 *  - /app/sheet/{sheetId}/presence (looser limit ~20 msg/s protecting presence Redis fan-out)
 *
 * Separate buckets are maintained per channel so presence bursts never starve op delivery
 * and vice versa. Exceeded frames are dropped before reaching @MessageMapping controllers and
 * an error notification is sent to the caller's /user/queue/errors destination.
 */
@Component
public class RateLimitInterceptor implements ChannelInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);

    private static final Pattern OP_SEND_PATTERN = Pattern.compile("^/app/sheet/([0-9a-fA-F-]+)/op$");
    private static final Pattern PRESENCE_SEND_PATTERN = Pattern.compile("^/app/sheet/([0-9a-fA-F-]+)/presence$");

    private final SimpMessagingTemplate messagingTemplate;
    private final long opCapacity;
    private final long opRefillPerSecond;
    private final long presenceCapacity;
    private final long presenceRefillPerSecond;

    private final ConcurrentHashMap<String, Bucket> opBuckets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Bucket> presenceBuckets = new ConcurrentHashMap<>();

    public RateLimitInterceptor(
            @Lazy SimpMessagingTemplate messagingTemplate,
            @Value("${gridsync.rate-limit.op.capacity:10}") long opCapacity,
            @Value("${gridsync.rate-limit.op.refill-per-second:5}") long opRefillPerSecond,
            @Value("${gridsync.rate-limit.presence.capacity:20}") long presenceCapacity,
            @Value("${gridsync.rate-limit.presence.refill-per-second:20}") long presenceRefillPerSecond) {
        this.messagingTemplate = messagingTemplate;
        this.opCapacity = opCapacity;
        this.opRefillPerSecond = opRefillPerSecond;
        this.presenceCapacity = presenceCapacity;
        this.presenceRefillPerSecond = presenceRefillPerSecond;
    }

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || !StompCommand.SEND.equals(accessor.getCommand())) {
            return message;
        }

        String destination = accessor.getDestination();
        if (destination == null) {
            return message;
        }

        boolean isOp = OP_SEND_PATTERN.matcher(destination).matches();
        boolean isPresence = !isOp && PRESENCE_SEND_PATTERN.matcher(destination).matches();
        if (!isOp && !isPresence) {
            return message;
        }

        JwtAuthInterceptor.UserPrincipal principal = (accessor.getUser() instanceof JwtAuthInterceptor.UserPrincipal u) ? u : null;
        String userKey = principal != null ? principal.getUserId().toString() : "anonymous";
        String sessionId = accessor.getSessionId() != null ? accessor.getSessionId() : "no-session";
        String bucketKey = userKey + ":" + sessionId;

        Bucket bucket = isOp
                ? opBuckets.computeIfAbsent(bucketKey, k -> buildBucket(opCapacity, opRefillPerSecond))
                : presenceBuckets.computeIfAbsent(bucketKey, k -> buildBucket(presenceCapacity, presenceRefillPerSecond));

        if (!bucket.tryConsume(1)) {
            String channelLabel = isOp ? "op" : "presence";
            log.warn("Rate limit exceeded on {} channel for key={} dest={}", channelLabel, bucketKey, destination);
            if (principal != null) {
                String opIdStr = StompPayloadHelper.extractOpIdOrUnknown(message);
                messagingTemplate.convertAndSendToUser(
                        principal.getName(),
                        "/queue/errors",
                        Map.of(
                                "error", "Rate limit exceeded on " + channelLabel + " channel",
                                "opId", opIdStr,
                                "traceId", TraceContext.currentOrGenerate()
                        )
                );
            }
            return null;
        }

        return message;
    }

    @EventListener
    public void handleSessionDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        if (sessionId == null) {
            return;
        }
        String suffix = ":" + sessionId;
        opBuckets.keySet().removeIf(k -> k.endsWith(suffix));
        presenceBuckets.keySet().removeIf(k -> k.endsWith(suffix));
    }

    private Bucket buildBucket(long capacity, long refillPerSecond) {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(capacity).refillGreedy(refillPerSecond, Duration.ofSeconds(1)))
                .build();
    }
}
