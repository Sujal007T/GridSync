package com.gridsync.observability;

import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Propagates per-session and per-frame traceId into MDC across both the inbound NIO
 * thread (preSend) and the worker thread executing @MessageMapping controllers (beforeHandle).
 */
@Component
public class MdcChannelInterceptor implements ExecutorChannelInterceptor {

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor != null) {
            String traceId = resolveAndPersistTraceId(accessor);
            TraceContext.bind(traceId, accessor.getSessionId());
        }
        return message;
    }

    @Override
    public void afterSendCompletion(Message<?> message, MessageChannel channel, boolean sent, Exception ex) {
        TraceContext.clear();
    }

    @Override
    public Message<?> beforeHandle(Message<?> message, MessageChannel channel, MessageHandler handler) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor != null) {
            String traceId = resolveAndPersistTraceId(accessor);
            TraceContext.bind(traceId, accessor.getSessionId());
        }
        return message;
    }

    @Override
    public void afterMessageHandled(Message<?> message, MessageChannel channel, MessageHandler handler, Exception ex) {
        TraceContext.clear();
    }

    private String resolveAndPersistTraceId(StompHeaderAccessor accessor) {
        String headerTrace = accessor.getFirstNativeHeader(TraceContext.TRACE_HEADER);
        Map<String, Object> attrs = accessor.getSessionAttributes();

        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
            String sessionTrace = (headerTrace != null && !headerTrace.isBlank())
                    ? headerTrace.trim()
                    : (attrs != null && attrs.get(TraceContext.TRACE_ID) instanceof String s && !s.isBlank())
                        ? s
                        : TraceContext.newTraceId();
            if (attrs != null) {
                attrs.put(TraceContext.TRACE_ID, sessionTrace);
            }
            return sessionTrace;
        }

        if (headerTrace != null && !headerTrace.isBlank()) {
            return headerTrace.trim();
        }
        if (attrs != null && attrs.get(TraceContext.TRACE_ID) instanceof String sessionTrace && !sessionTrace.isBlank()) {
            return sessionTrace;
        }
        String fallback = TraceContext.newTraceId();
        if (attrs != null) {
            attrs.put(TraceContext.TRACE_ID, fallback);
        }
        return fallback;
    }
}
