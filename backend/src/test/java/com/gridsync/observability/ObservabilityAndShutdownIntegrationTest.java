package com.gridsync.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gridsync.BackendApplication;
import com.gridsync.TestcontainersConfiguration;
import com.gridsync.crdt.HybridLogicalClock;
import com.gridsync.presence.PresenceType;
import com.gridsync.presence.PresenceUpdate;
import com.gridsync.security.JwtService;
import com.gridsync.security.SheetMemberEntity;
import com.gridsync.security.SheetMemberRepository;
import com.gridsync.sheet.Op;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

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
@ExtendWith(OutputCaptureExtension.class)
public class ObservabilityAndShutdownIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private SheetMemberRepository sheetMemberRepository;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private StringRedisTemplate redisTemplate;

    private HttpClient httpClient;
    private WebSocketStompClient stompClient;

    @BeforeEach
    void setup() {
        httpClient = HttpClient.newHttpClient();
        stompClient = new WebSocketStompClient(
                new SockJsClient(List.of(new WebSocketTransport(new StandardWebSocketClient())))
        );
        stompClient.setMessageConverter(new MappingJackson2MessageConverter());
    }

    private StompSession connectWs(int targetPort, String token, String traceId) throws Exception {
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + token);
        if (traceId != null) {
            headers.add(TraceContext.TRACE_HEADER, traceId);
        }
        return stompClient.connectAsync(
                "ws://localhost:" + targetPort + "/ws-grid",
                new WebSocketHttpHeaders(),
                headers,
                new StompSessionHandlerAdapter() {}
        ).get(5, TimeUnit.SECONDS);
    }

    @Test
    void structuredMdcTraceIdPropagatesThroughOpsRedisRelayAndStompErrors(CapturedOutput output) throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        UUID forbiddenSheetId = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, memberId));
        String token = jwtService.generateDevToken(memberId);

        // REST correlation ID echoed back in header and captured in MDC
        HttpResponse<String> restRes = httpClient.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/sheets/" + sheetId + "/ops?sinceSeq=0"))
                        .header("Authorization", "Bearer " + token)
                        .header(TraceContext.TRACE_HEADER, "trace-rest-123")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, restRes.statusCode());
        assertEquals("trace-rest-123", restRes.headers().firstValue(TraceContext.TRACE_HEADER).orElse(null));

        // STOMP traceId propagated into logs across SheetService -> Redis publisher -> Redis listener
        StompSession session = connectWs(port, token, "trace-ws-relay-77");
        BlockingQueue<Map<String, String>> errors = new LinkedBlockingQueue<>();
        session.subscribe("/user/queue/errors", new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return Map.class;
            }

            @Override
            @SuppressWarnings("unchecked")
            public void handleFrame(StompHeaders headers, Object payload) {
                if (payload instanceof Map<?, ?> map) {
                    errors.add((Map<String, String>) map);
                }
            }
        });
        Thread.sleep(250);

        HybridLogicalClock hlc = HybridLogicalClock.now(memberId, Clock.systemUTC());
        String payload = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"v1\"}",
                UUID.randomUUID(), UUID.randomUUID());
        session.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payload, hlc));
        Thread.sleep(400);

        assertTrue(output.getAll().contains("traceId=trace-ws-relay-77"),
                "Expected MDC traceId=trace-ws-relay-77 in backend logs across controller/Redis relay");

        // Error frame sent to /user/queue/errors includes traceId matching server logs
        StompHeaders sendHeaders = new StompHeaders();
        sendHeaders.setDestination("/app/sheet/" + forbiddenSheetId + "/op");
        sendHeaders.add(TraceContext.TRACE_HEADER, "trace-err-403");
        session.send(sendHeaders, new Op(forbiddenSheetId, UUID.randomUUID(), "CELL_SET", payload, hlc));

        Map<String, String> errFrame = errors.poll(5, TimeUnit.SECONDS);
        assertNotNull(errFrame, "Expected error frame in /user/queue/errors");
        assertEquals("trace-err-403", errFrame.get("traceId"),
                "STOMP error payload must carry traceId so user reports correlate cleanly with server logs");
        assertTrue(output.getAll().contains("traceId=trace-err-403"),
                "Rejected frame log line should record traceId=trace-err-403");
    }

    @Test
    void metricsCountAppliedOpsExactContestedMergeConflictsWebSocketGaugeAndExposePrometheus() throws Exception {
        UUID sheetId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID rowId = UUID.randomUUID();
        UUID colId = UUID.randomUUID();
        sheetMemberRepository.save(new SheetMemberEntity(sheetId, userId));
        String token = jwtService.generateDevToken(userId);

        double opsBefore = meterRegistry.get("gridsync.ops.applied").counter().count();
        double conflictsBefore = meterRegistry.get("gridsync.merge.conflicts").counter().count();
        double wsBefore = meterRegistry.get("gridsync.websocket.sessions").gauge().value();

        StompSession session = connectWs(port, token, "trace-metrics-1");
        Thread.sleep(200);
        assertEquals(wsBefore + 1.0, meterRegistry.get("gridsync.websocket.sessions").gauge().value(),
                "WebSocket gauge should increment on session connect");

        // First insert on a brand new cell: ops +1, merge conflicts MUST stay unchanged (+0)
        HybridLogicalClock hlc1 = HybridLogicalClock.now(userId, Clock.systemUTC());
        UUID dupOpId = UUID.randomUUID();
        String payload1 = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"first\"}", rowId, colId);
        session.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, dupOpId, "CELL_SET", payload1, hlc1));
        Thread.sleep(300);

        assertEquals(opsBefore + 1.0, meterRegistry.get("gridsync.ops.applied").counter().count());
        assertEquals(conflictsBefore, meterRegistry.get("gridsync.merge.conflicts").counter().count(),
                "First-ever insert via ON CONFLICT DO NOTHING must NOT count as a merge conflict");

        // Replay exact same opId: idempotency no-op, neither counter increases
        session.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, dupOpId, "CELL_SET", payload1, hlc1));
        Thread.sleep(300);
        assertEquals(opsBefore + 1.0, meterRegistry.get("gridsync.ops.applied").counter().count());
        assertEquals(conflictsBefore, meterRegistry.get("gridsync.merge.conflicts").counter().count());

        // Second op on SAME existing cell: hits findWithLockBySheetIdAndRowIdAndColId + CrdtMerger.merge -> conflict +1
        HybridLogicalClock hlc2 = new HybridLogicalClock(hlc1.physicalTime() + 10, 0, userId);
        String payload2 = String.format("{\"rowId\":\"%s\",\"colId\":\"%s\",\"value\":\"contested\"}", rowId, colId);
        session.send("/app/sheet/" + sheetId + "/op", new Op(sheetId, UUID.randomUUID(), "CELL_SET", payload2, hlc2));
        Thread.sleep(300);

        assertEquals(opsBefore + 2.0, meterRegistry.get("gridsync.ops.applied").counter().count());
        assertEquals(conflictsBefore + 1.0, meterRegistry.get("gridsync.merge.conflicts").counter().count(),
                "Existing row lock-and-merge path must increment gridsync.merge.conflicts by 1");

        // Disconnect decrements WebSocket gauge back down
        session.disconnect();
        Thread.sleep(300);
        assertEquals(wsBefore, meterRegistry.get("gridsync.websocket.sessions").gauge().value(),
                "WebSocket gauge should decrement on SessionDisconnectEvent");

        // Verify Actuator Prometheus scrape endpoint exposes all metrics
        HttpResponse<String> prom = httpClient.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/prometheus")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, prom.statusCode());
        assertTrue(prom.body().contains("gridsync_ops_applied_total"));
        assertTrue(prom.body().contains("gridsync_merge_conflicts_total"));
        assertTrue(prom.body().contains("gridsync_websocket_sessions"));
        assertTrue(prom.body().contains("redis_publish_errors_total"));

        // Verify /health and /ready endpoints
        HttpResponse<String> health = httpClient.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        HttpResponse<String> ready = httpClient.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/ready")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, health.statusCode());
        assertEquals(200, ready.statusCode());
        ObjectMapper mapper = new ObjectMapper();
        JsonNode readyJson = mapper.readTree(ready.body());
        assertEquals("UP", readyJson.path("status").asText(), "Ready body: " + ready.body());
        assertEquals("UP", readyJson.path("components").path("db").path("status").asText(), "Ready body: " + ready.body());
        assertEquals("UP", readyJson.path("components").path("redis").path("status").asText(), "Ready body: " + ready.body());
    }

    @Test
    void readinessFailsWhenRedisIsDownAndGracefulShutdownCleansRedisPresenceKeyViaDisconnectEvent() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        try (PostgreSQLContainer pg = new PostgreSQLContainer(DockerImageName.parse("postgres:16"));
             GenericContainer<?> rd = new GenericContainer<>(DockerImageName.parse("redis:7")).withExposedPorts(6379)) {
            pg.start();
            rd.start();

            ConfigurableApplicationContext isolatedCtx = new SpringApplicationBuilder(BackendApplication.class)
                    .run(
                            "--server.port=0",
                            "--spring.datasource.url=" + pg.getJdbcUrl(),
                            "--spring.datasource.username=" + pg.getUsername(),
                            "--spring.datasource.password=" + pg.getPassword(),
                            "--spring.flyway.url=" + pg.getJdbcUrl(),
                            "--spring.flyway.user=" + pg.getUsername(),
                            "--spring.flyway.password=" + pg.getPassword(),
                            "--spring.data.redis.host=" + rd.getHost(),
                            "--spring.data.redis.port=" + rd.getMappedPort(6379),
                            "--presence.ttl-seconds=30"
                    );

            try {
                int isolatedPort = Integer.parseInt(isolatedCtx.getEnvironment().getProperty("local.server.port"));
                JwtService isolatedJwt = isolatedCtx.getBean(JwtService.class);
                SheetMemberRepository isolatedMembers = isolatedCtx.getBean(SheetMemberRepository.class);

                UUID sheetId = UUID.randomUUID();
                UUID userId = UUID.randomUUID();
                isolatedMembers.save(new SheetMemberEntity(sheetId, userId));

                StompSession session = connectWs(isolatedPort, isolatedJwt.generateDevToken(userId), "trace-shutdown-1");
                session.subscribe("/topic/presence/" + sheetId, new StompSessionHandlerAdapter() {});
                session.send("/app/sheet/" + sheetId + "/presence", new PresenceUpdate(PresenceType.JOIN, "r1", "c1"));

                String redisKey = "presence:state:" + sheetId + ":" + userId;
                RedisClient externalRedis = RedisClient.create("redis://" + rd.getHost() + ":" + rd.getMappedPort(6379));
                try (StatefulRedisConnection<String, String> conn = externalRedis.connect()) {
                    // Wait briefly until JOIN lands in Redis (with 30s TTL)
                    long deadline = System.currentTimeMillis() + 5_000;
                    while (conn.sync().get(redisKey) == null && System.currentTimeMillis() < deadline) {
                        Thread.sleep(50);
                    }
                    assertNotNull(conn.sync().get(redisKey), "Active presence key must exist in Redis before shutdown");
                    assertTrue(conn.sync().ttl(redisKey) > 10, "TTL should be ~30s before shutdown");

                    // Trigger graceful shutdown WITHOUT disconnecting the client first
                    isolatedCtx.close();

                    // SessionDisconnectEvent must fire during shutdown and remove the key IMMEDIATELY (not 30s TTL!)
                    assertNull(conn.sync().get(redisKey),
                            "Graceful shutdown must drain WebSocket sessions and delete Redis presence key via SessionDisconnectEvent immediately");
                } finally {
                    externalRedis.shutdown();
                }

                // Separate check: verify /ready returns 503 when Redis goes down while /health stays 200
                try (ConfigurableApplicationContext downRedisCtx = new SpringApplicationBuilder(BackendApplication.class)
                        .run(
                                "--server.port=0",
                                "--spring.datasource.url=" + pg.getJdbcUrl(),
                                "--spring.datasource.username=" + pg.getUsername(),
                                "--spring.datasource.password=" + pg.getPassword(),
                                "--spring.flyway.url=" + pg.getJdbcUrl(),
                                "--spring.flyway.user=" + pg.getUsername(),
                                "--spring.flyway.password=" + pg.getPassword(),
                                "--spring.data.redis.host=" + rd.getHost(),
                                "--spring.data.redis.port=" + rd.getMappedPort(6379)
                        )) {
                    int probePort = Integer.parseInt(downRedisCtx.getEnvironment().getProperty("local.server.port"));
                    assertEquals(200, httpClient.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + probePort + "/ready")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()).statusCode());

                    rd.stop();

                    HttpResponse<String> livenessDownRedis = httpClient.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + probePort + "/health")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());
                    HttpResponse<String> readyDownRedis = httpClient.send(
                            HttpRequest.newBuilder(URI.create("http://localhost:" + probePort + "/ready")).GET().build(),
                            HttpResponse.BodyHandlers.ofString());

                    assertEquals(200, livenessDownRedis.statusCode(), "/health liveness stays 200 while JVM is up");
                    assertEquals(503, readyDownRedis.statusCode(), "/ready must report 503 when Redis is unreachable");
                    JsonNode downJson = mapper.readTree(readyDownRedis.body());
                    assertEquals("DOWN", downJson.path("status").asText(), "Ready body: " + readyDownRedis.body());
                    assertEquals("DOWN", downJson.path("components").path("redis").path("status").asText(),
                            "Ready body: " + readyDownRedis.body());
                }
            } finally {
                if (isolatedCtx.isActive()) {
                    isolatedCtx.close();
                }
            }
        }
    }
}
