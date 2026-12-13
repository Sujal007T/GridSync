package com.gridsync.presence;

import com.gridsync.TestcontainersConfiguration;
import com.gridsync.persistence.OpLogRepository;
import com.gridsync.security.JwtService;
import com.gridsync.security.SheetMemberEntity;
import com.gridsync.security.SheetMemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.converter.MappingJackson2MessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import org.springframework.web.socket.sockjs.client.SockJsClient;
import org.springframework.web.socket.sockjs.client.Transport;
import org.springframework.web.socket.sockjs.client.TransportRequest;
import org.springframework.web.socket.sockjs.client.WebSocketTransport;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "presence.ttl-seconds=2"
)
@Import(TestcontainersConfiguration.class)
public class PresenceIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private SheetMemberRepository sheetMemberRepository;

    @Autowired
    private OpLogRepository opLogRepository;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private PresenceService presenceService;

    private String wsUrl;
    private String restBaseUrl;

    @BeforeEach
    public void setup() {
        this.wsUrl = "ws://localhost:" + port + "/ws-grid";
        this.restBaseUrl = "http://localhost:" + port;
    }

    private record ClientHandle(StompSession session, AtomicReference<WebSocketSession> rawSession) {}

    private ClientHandle connectClient(String token) throws Exception {
        AtomicReference<WebSocketSession> rawSession = new AtomicReference<>();
        Transport trackingTransport = new WebSocketTransport(new StandardWebSocketClient()) {
            @Override
            public CompletableFuture<WebSocketSession> connectAsync(TransportRequest request, WebSocketHandler handler) {
                return super.connectAsync(request, handler).thenApply(session -> {
                    rawSession.set(session);
                    return session;
                });
            }
        };
        WebSocketStompClient client = new WebSocketStompClient(new SockJsClient(List.of(trackingTransport)));
        client.setMessageConverter(new MappingJackson2MessageConverter());

        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", "Bearer " + token);
        StompSession session = client
                .connectAsync(wsUrl, new WebSocketHttpHeaders(), connectHeaders, new StompSessionHandlerAdapter() {})
                .get(5, TimeUnit.SECONDS);
        return new ClientHandle(session, rawSession);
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

    private PresenceEvent awaitPresenceEvent(
            BlockingQueue<PresenceEvent> queue,
            UUID expectedUserId,
            PresenceType expectedType,
            long timeoutSeconds) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            PresenceEvent next = queue.poll(Math.max(50, remainingMs), TimeUnit.MILLISECONDS);
            if (next != null && next.userId().equals(expectedUserId) && next.type() == expectedType) {
                return next;
            }
        }
        fail("Timed out waiting for PresenceEvent type=" + expectedType + " from user=" + expectedUserId);
        return null;
    }

    @Test
    public void twoClientsSeePresence_isolatedFromOpChannel_andGracefulDisconnectRemovesEntry() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID userA = UUID.randomUUID();
        UUID userB = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userA));
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userB));

        String tokenA = jwtService.generateDevToken(userA);
        String tokenB = jwtService.generateDevToken(userB);

        ClientHandle clientA = connectClient(tokenA);
        ClientHandle clientB = connectClient(tokenB);

        BlockingQueue<PresenceEvent> queueA = subscribePresence(clientA.session(), sheetId);
        BlockingQueue<PresenceEvent> queueB = subscribePresence(clientB.session(), sheetId);
        BlockingQueue<Object> opQueueB = new LinkedBlockingQueue<>();
        clientB.session().subscribe("/topic/sheet/" + sheetId, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Object.class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                opQueueB.add(payload);
            }
        });

        // Allow STOMP SUBSCRIBE frames to register with SimpleBroker & SessionSubscribeEvent
        Thread.sleep(250);

        // Both join and userA moves cursor
        clientA.session().send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, null, null));
        clientB.session().send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, null, null));

        PresenceEvent joinAOnB = awaitPresenceEvent(queueB, userA, PresenceType.JOIN, 5);
        PresenceEvent joinBOnA = awaitPresenceEvent(queueA, userB, PresenceType.JOIN, 5);
        assertEquals(sheetId, joinAOnB.sheetId());
        assertEquals(2L, joinAOnB.ttlSeconds());
        assertNotNull(joinAOnB.color());
        assertNotNull(joinBOnA.color());

        clientA.session().send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.CURSOR, "r1", "c2"));
        PresenceEvent cursorAOnB = awaitPresenceEvent(queueB, userA, PresenceType.CURSOR, 5);
        assertEquals("r1", cursorAOnB.rowId());
        assertEquals("c2", cursorAOnB.colId());

        // REST active snapshot contains both users
        List<PresenceEvent> snapshot = presenceService.getActivePresence(sheetId);
        assertTrue(snapshot.stream().anyMatch(e -> e.userId().equals(userA)));
        assertTrue(snapshot.stream().anyMatch(e -> e.userId().equals(userB)));

        // Strictly isolated from durable op_log and op broadcast channel
        assertEquals(0, opLogRepository.findBySheetIdAndSeqGreaterThanOrderBySeqAsc(sheetId, 0L).size());
        assertNull(opQueueB.poll(200, TimeUnit.MILLISECONDS), "Presence must not emit onto /topic/sheet/{sheetId}");

        // Graceful disconnect removes presence immediately and notifies peer
        clientA.session().send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.LEAVE, null, null));
        clientA.session().disconnect();
        PresenceEvent leaveAOnB = awaitPresenceEvent(queueB, userA, PresenceType.LEAVE, 5);
        assertEquals(PresenceType.LEAVE, leaveAOnB.type());
        assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey("presence:state:" + sheetId + ":" + userA)));

        clientB.session().disconnect();
    }

    @Test
    public void ungracefulWebSocketClose_triggersLeaveAndRemovesPresence() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID observerId = UUID.randomUUID();
        UUID droppingUserId = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, observerId));
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, droppingUserId));

        ClientHandle observer = connectClient(jwtService.generateDevToken(observerId));
        ClientHandle dropping = connectClient(jwtService.generateDevToken(droppingUserId));

        BlockingQueue<PresenceEvent> observerQueue = subscribePresence(observer.session(), sheetId);
        subscribePresence(dropping.session(), sheetId);
        Thread.sleep(250);

        dropping.session().send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, "r9", "c9"));
        awaitPresenceEvent(observerQueue, droppingUserId, PresenceType.JOIN, 5);
        assertTrue(Boolean.TRUE.equals(redisTemplate.hasKey("presence:state:" + sheetId + ":" + droppingUserId)));

        // Simulate abrupt tab/network drop WITHOUT sending STOMP DISCONNECT frame
        WebSocketSession rawSession = dropping.rawSession().get();
        assertNotNull(rawSession, "Expected underlying WebSocketSession to be captured");
        rawSession.close(new CloseStatus(3001, "simulated-drop"));

        PresenceEvent leaveEvent = awaitPresenceEvent(observerQueue, droppingUserId, PresenceType.LEAVE, 5);
        assertEquals(droppingUserId, leaveEvent.userId());
        assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey("presence:state:" + sheetId + ":" + droppingUserId)));

        observer.session().disconnect();
    }

    @Test
    public void silentHalfOpenClient_expiresAutomaticallyAfterRedisTtl() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userId));

        // Seed presence directly without an active STOMP session, so no SessionDisconnectEvent fires
        presenceService.handlePresenceUpdate(sheetId, userId, new PresenceUpdate(PresenceType.JOIN, "r3", "c4"));
        List<PresenceEvent> beforeExpiry = presenceService.getActivePresence(sheetId);
        assertEquals(1, beforeExpiry.size());
        assertEquals(userId, beforeExpiry.getFirst().userId());

        // presence.ttl-seconds=2 in this test; wait slightly over 2 seconds without any heartbeat
        Thread.sleep(2500);

        List<PresenceEvent> afterExpiry = presenceService.getActivePresence(sheetId);
        assertTrue(afterExpiry.isEmpty(), "Expected presence key to expire in Redis after TTL window");
    }

    @Test
    public void restPresenceEndpoint_enforcesJwtAndSheetMembership() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID memberUser = UUID.randomUUID();
        UUID outsiderUser = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, memberUser));

        HttpClient http = HttpClient.newHttpClient();
        URI endpoint = URI.create(restBaseUrl + "/api/sheets/" + sheetId + "/presence");

        HttpResponse<String> unauth = http.send(
                HttpRequest.newBuilder(endpoint).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, unauth.statusCode());

        HttpResponse<String> forbidden = http.send(
                HttpRequest.newBuilder(endpoint)
                        .header("Authorization", "Bearer " + jwtService.generateDevToken(outsiderUser))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, forbidden.statusCode());

        HttpResponse<String> ok = http.send(
                HttpRequest.newBuilder(endpoint)
                        .header("Authorization", "Bearer " + jwtService.generateDevToken(memberUser))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ok.statusCode());
        assertEquals("[]", ok.body());
    }
}
