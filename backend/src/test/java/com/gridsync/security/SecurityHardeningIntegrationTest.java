package com.gridsync.security;

import com.gridsync.TestcontainersConfiguration;
import com.gridsync.crdt.HybridLogicalClock;
import com.gridsync.persistence.OpLogRepository;
import com.gridsync.presence.PresenceEvent;
import com.gridsync.presence.PresenceType;
import com.gridsync.presence.PresenceUpdate;
import com.gridsync.sheet.Op;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
public class SecurityHardeningIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private SheetMemberRepository sheetMemberRepository;

    @Autowired
    private OpLogRepository opLogRepository;

    private HttpClient httpClient;
    private WebSocketStompClient stompClient;

    @BeforeEach
    void setup() {
        httpClient = HttpClient.newHttpClient();
        SockJsClient sockJsClient = new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient())));
        stompClient = new WebSocketStompClient(sockJsClient);
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
    }

    private String baseHttpUrl() {
        return "http://localhost:" + port;
    }

    private StompSession connectWs(String token) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        return stompClient.connectAsync(
                "ws://localhost:" + port + "/ws-grid",
                new WebSocketHttpHeaders(),
                headers,
                new StompSessionHandlerAdapter() {}
        ).get(5, TimeUnit.SECONDS);
    }

    @SuppressWarnings("unchecked")
    private BlockingQueue<Map<String, String>> subscribeErrors(StompSession session) {
        BlockingQueue<Map<String, String>> errors = new LinkedBlockingQueue<>();
        session.subscribe("/user/queue/errors", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                if (payload instanceof Map<?, ?> map) {
                    errors.add((Map<String, String>) map);
                }
            }
        });
        return errors;
    }

    private BlockingQueue<PresenceEvent> subscribePresence(StompSession session, UUID sheetId) {
        BlockingQueue<PresenceEvent> events = new LinkedBlockingQueue<>();
        session.subscribe("/topic/presence/" + sheetId, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return PresenceEvent.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                if (payload instanceof PresenceEvent event) {
                    events.add(event);
                }
            }
        });
        return events;
    }

    @Test
    void corsExplicitlyAllowsConfiguredOriginsAndRejectsUnknownOriginsForRestAndWebSocket() throws Exception {
        UUID sheetId = UUID.randomUUID();
        String allowedOrigin = "http://localhost:5173";
        String evilOrigin = "https://evil.example.com";

        // REST preflight allowed
        HttpResponse<String> restAllowed = httpClient.send(
                HttpRequest.newBuilder(URI.create(baseHttpUrl() + "/api/sheets/" + sheetId + "/ops"))
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .header("Origin", allowedOrigin)
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization")
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, restAllowed.statusCode());
        assertEquals(allowedOrigin, restAllowed.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        // REST preflight rejected
        HttpResponse<String> restRejected = httpClient.send(
                HttpRequest.newBuilder(URI.create(baseHttpUrl() + "/api/sheets/" + sheetId + "/ops"))
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .header("Origin", evilOrigin)
                        .header("Access-Control-Request-Method", "GET")
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(403, restRejected.statusCode());
        assertTrue(restRejected.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

        // WebSocket / SockJS handshake allowed
        HttpResponse<String> wsAllowed = httpClient.send(
                HttpRequest.newBuilder(URI.create(baseHttpUrl() + "/ws-grid/info"))
                        .GET()
                        .header("Origin", allowedOrigin)
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, wsAllowed.statusCode());
        assertEquals(allowedOrigin, wsAllowed.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        // WebSocket / SockJS handshake rejected
        HttpResponse<String> wsRejected = httpClient.send(
                HttpRequest.newBuilder(URI.create(baseHttpUrl() + "/ws-grid/info"))
                        .GET()
                        .header("Origin", evilOrigin)
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(403, wsRejected.statusCode());
        assertTrue(wsRejected.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

        // Actual WebSocket upgrade + STOMP CONNECT handshake directly against /ws-grid/websocket
        String token = jwtService.generateDevToken(UUID.randomUUID());
        WebSocketStompClient rawWsStompClient = new WebSocketStompClient(new StandardWebSocketClient());
        rawWsStompClient.setMessageConverter(new MappingJackson2MessageConverter());

        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", "Bearer " + token);

        WebSocketHttpHeaders allowedWsHeaders = new WebSocketHttpHeaders();
        allowedWsHeaders.add("Origin", allowedOrigin);
        StompSession allowedSession = rawWsStompClient.connectAsync(
                "ws://localhost:" + port + "/ws-grid/websocket",
                allowedWsHeaders,
                connectHeaders,
                new StompSessionHandlerAdapter() {}
        ).get(5, TimeUnit.SECONDS);
        assertTrue(allowedSession.isConnected(), "WebSocket STOMP CONNECT from allowed origin must succeed");
        allowedSession.disconnect();

        WebSocketHttpHeaders evilWsHeaders = new WebSocketHttpHeaders();
        evilWsHeaders.add("Origin", evilOrigin);
        java.util.concurrent.ExecutionException wsUpgradeRejected = assertThrows(
                java.util.concurrent.ExecutionException.class,
                () -> rawWsStompClient.connectAsync(
                        "ws://localhost:" + port + "/ws-grid/websocket",
                        evilWsHeaders,
                        connectHeaders,
                        new StompSessionHandlerAdapter() {}
                ).get(5, TimeUnit.SECONDS),
                "WebSocket STOMP CONNECT handshake from disallowed origin must be rejected"
        );
        String rejectionMsg = String.valueOf(wsUpgradeRejected.getMessage()) + " | "
                + (wsUpgradeRejected.getCause() != null ? String.valueOf(wsUpgradeRejected.getCause().getMessage()) : "");
        assertTrue(
                rejectionMsg.contains("403")
                        || rejectionMsg.contains("Unexpected Status Code")
                        || rejectionMsg.contains("handshake"),
                "Expected 403 / handshake rejection, got: " + rejectionMsg
        );
    }

    @Test
    void rateLimitingEnforcedIndependentlyOnBothOpAndPresenceChannelsPerConnection() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userA));
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userB));

        StompSession sessionA = connectWs(jwtService.generateDevToken(userA));
        StompSession sessionB = connectWs(jwtService.generateDevToken(userB));

        BlockingQueue<Map<String, String>> errorsA = subscribeErrors(sessionA);
        BlockingQueue<PresenceEvent> presenceEventsA = subscribePresence(sessionA, sheetId);
        Thread.sleep(300);

        // 1. Flood /app/sheet/{sheetId}/op with 15 rapid ops (default capacity = 10)
        UUID rowId = UUID.randomUUID();
        UUID colId = UUID.randomUUID();
        for (int i = 0; i < 15; i++) {
            HybridLogicalClock hlc = HybridLogicalClock.now(userA, Clock.systemUTC());
            String payload = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"op-%d\"}", rowId, colId, i);
            sessionA.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payload, hlc));
        }

        Map<String, String> opRateError = errorsA.poll(5, TimeUnit.SECONDS);
        assertNotNull(opRateError, "Expected rate-limit error frame when flooding op channel");
        assertTrue(opRateError.get("error").contains("Rate limit exceeded on op channel"),
                "Unexpected op rate error: " + opRateError);
        // Drain remaining rate-limit notifications cleanly
        Thread.sleep(300);
        errorsA.clear();

        int persistedCountAfterOpFlood = opLogRepository.findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, 0L).size();
        assertTrue(persistedCountAfterOpFlood <= 10,
                "Bucket4j op cap (10) must drop excess flooded ops before hitting DB; got " + persistedCountAfterOpFlood);

        // 2. Presence bucket on the SAME connection is isolated and still succeeds
        sessionA.send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, null, null));
        PresenceEvent joinA = presenceEventsA.poll(5, TimeUnit.SECONDS);
        assertNotNull(joinA, "Op-channel rate limit must not exhaust presence channel bucket");
        assertEquals(userA, joinA.userId());

        // 3. Separate connection (userB) is unaffected and can still submit ops
        HybridLogicalClock hlcB = HybridLogicalClock.now(userB, Clock.systemUTC());
        String payloadB = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"from-B\"}", rowId, colId);
        sessionB.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payloadB, hlcB));
        Thread.sleep(300);
        assertEquals(persistedCountAfterOpFlood + 1,
                opLogRepository.findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, 0L).size());

        // 4. Flood /app/sheet/{sheetId}/presence with 30 rapid updates (default capacity = 20)
        presenceEventsA.clear();
        for (int i = 0; i < 30; i++) {
            sessionA.send("/app/sheet/" + sheetId + "/presence",
                    new PresenceUpdate(PresenceType.CURSOR, "r" + i, "c" + i));
        }

        Map<String, String> presenceRateError = errorsA.poll(5, TimeUnit.SECONDS);
        assertNotNull(presenceRateError, "Expected rate-limit error frame when flooding presence channel");
        assertTrue(presenceRateError.get("error").contains("Rate limit exceeded on presence channel"),
                "Unexpected presence rate error: " + presenceRateError);

        Thread.sleep(300);
        assertTrue(presenceEventsA.size() <= 20,
                "Bucket4j presence cap (20) must cap flooded presence broadcasts; received " + presenceEventsA.size());

        sessionA.disconnect();
        sessionB.disconnect();
    }

    @Test
    void midSessionRevocationRejectsNextCallAcrossAllRestAndWebSocketEndpoints() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        SheetMemberEntity membership = sheetMemberRepository.save(new SheetMemberEntity(sheetId, userId));
        String token = jwtService.generateDevToken(userId);

        // Two active WS connections for the same member so both WS channels can be tested cleanly post-revocation
        StompSession opSession = connectWs(token);
        StompSession presenceSession = connectWs(token);

        BlockingQueue<Map<String, String>> opErrors = subscribeErrors(opSession);
        BlockingQueue<Map<String, String>> presenceErrors = subscribeErrors(presenceSession);
        BlockingQueue<PresenceEvent> presenceBroadcasts = subscribePresence(presenceSession, sheetId);
        Thread.sleep(300);

        // 1. Pre-revocation baseline: every endpoint succeeds
        HybridLogicalClock hlc1 = HybridLogicalClock.now(userId, Clock.systemUTC());
        String payload1 = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"before-revoke\"}",
                UUID.randomUUID(), UUID.randomUUID());
        opSession.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payload1, hlc1));
        presenceSession.send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, "r1", "c1"));

        assertNotNull(presenceBroadcasts.poll(5, TimeUnit.SECONDS));
        Thread.sleep(200);
        assertEquals(1, opLogRepository.findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, 0L).size());

        assertEquals(200, getWithToken("/api/sheets/" + sheetId + "/ops?sinceSeq=0", token).statusCode());
        assertEquals(200, getWithToken("/api/sheets/" + sheetId + "/history/timeline", token).statusCode());
        assertEquals(200, getWithToken("/api/sheets/" + sheetId + "/history?at=" + hlc1.physicalTime(), token).statusCode());
        assertEquals(200, getWithToken("/api/sheets/" + sheetId + "/presence", token).statusCode());

        // 2. Revoke membership mid-session while token & sockets are still open
        sheetMemberRepository.delete(membership);
        presenceBroadcasts.clear();

        // 3. Very next call on EVERY endpoint must be rejected
        assertEquals(403, getWithToken("/api/sheets/" + sheetId + "/ops?sinceSeq=0", token).statusCode(),
                "GET /ops must re-check sheet_members on every call");
        assertEquals(403, getWithToken("/api/sheets/" + sheetId + "/history/timeline", token).statusCode(),
                "GET /history/timeline must re-check sheet_members on every call");
        assertEquals(403, getWithToken("/api/sheets/" + sheetId + "/history?at=" + hlc1.physicalTime(), token).statusCode(),
                "GET /history must re-check sheet_members on every call");
        assertEquals(403, getWithToken("/api/sheets/" + sheetId + "/presence", token).statusCode(),
                "GET /presence must re-check sheet_members on every call");

        // PresenceWebSocketController next SEND rejected
        presenceSession.send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.CURSOR, "r2", "c2"));
        Map<String, String> presenceRevokeErr = presenceErrors.poll(5, TimeUnit.SECONDS);
        assertNotNull(presenceRevokeErr, "Presence WS SEND must be rejected after mid-session revocation");
        assertTrue(presenceRevokeErr.get("error").contains("User does not have access to this sheet"));
        assertNull(presenceBroadcasts.poll(200, TimeUnit.MILLISECONDS),
                "Revoked user's presence cursor update must not broadcast");

        // SheetWebSocketController next SEND rejected
        HybridLogicalClock hlc2 = HybridLogicalClock.now(userId, Clock.systemUTC());
        String payload2 = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"after-revoke\"}",
                UUID.randomUUID(), UUID.randomUUID());
        opSession.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payload2, hlc2));
        Map<String, String> opRevokeErr = opErrors.poll(5, TimeUnit.SECONDS);
        assertNotNull(opRevokeErr, "Op WS SEND must be rejected after mid-session revocation");
        assertTrue(opRevokeErr.get("error").contains("User does not have access to this sheet"));
        assertEquals(1, opLogRepository.findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, 0L).size(),
                "Revoked op must not be written to op_log");
    }

    private HttpResponse<String> getWithToken(String path, String token) throws Exception {
        return httpClient.send(
                HttpRequest.newBuilder(URI.create(baseHttpUrl() + path))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }
}
