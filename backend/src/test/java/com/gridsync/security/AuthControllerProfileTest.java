package com.gridsync.security;

import com.gridsync.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.junit.jupiter.api.Assertions.*;

public class AuthControllerProfileTest {

    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @Import(TestcontainersConfiguration.class)
    @ActiveProfiles("prod")
    static class ProdProfileDisablesDevTokenTest {

        @LocalServerPort
        private int port;

        @Autowired
        private ApplicationContext context;

        @Autowired
        private SheetMemberRepository sheetMemberRepository;

        @Test
        void devTokenRejectedAndAutoMembershipBeanAbsentUnderProdProfile() throws Exception {
            assertTrue(context.getBeansOfType(DevSheetMembershipProvisioner.class).isEmpty(),
                    "DevSheetMembershipProvisioner must not be instantiated under prod profile");

            long countBefore = sheetMemberRepository.count();

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/dev-token"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );

            assertEquals(403, response.statusCode(), "dev-token must be rejected under prod profile");
            assertEquals(countBefore, sheetMemberRepository.count(),
                    "prod profile must never auto-create SheetMemberEntity rows");
        }
    }

    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @Import(TestcontainersConfiguration.class)
    static class DefaultNoActiveProfileDisablesDevTokenTest {

        @LocalServerPort
        private int port;

        @Autowired
        private ApplicationContext context;

        @Autowired
        private SheetMemberRepository sheetMemberRepository;

        @Test
        void devTokenRejectedAndAutoMembershipBeanAbsentWhenNoProfileSet() throws Exception {
            assertEquals(0, context.getEnvironment().getActiveProfiles().length,
                    "No Spring profile should be active in default test configuration");
            assertTrue(context.getBeansOfType(DevSheetMembershipProvisioner.class).isEmpty(),
                    "DevSheetMembershipProvisioner must not be instantiated when no profile is active");

            long countBefore = sheetMemberRepository.count();

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/dev-token"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );

            assertEquals(403, response.statusCode(), "dev-token must fail closed with 403 when no profile is active");
            assertEquals(countBefore, sheetMemberRepository.count(),
                    "default/no-profile startup must never auto-create SheetMemberEntity rows");
        }
    }

    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @Import(TestcontainersConfiguration.class)
    @ActiveProfiles("dev")
    static class DevProfileAllowsDevTokenTest {

        @LocalServerPort
        private int port;

        @Autowired
        private ApplicationContext context;

        @Autowired
        private SheetMemberRepository sheetMemberRepository;

        @Test
        void devTokenProvisionsMemberOnlyUnderDevProfile() throws Exception {
            assertFalse(context.getBeansOfType(DevSheetMembershipProvisioner.class).isEmpty(),
                    "DevSheetMembershipProvisioner must be active under dev profile");

            long countBefore = sheetMemberRepository.count();

            HttpClient client = HttpClient.newHttpClient();
            HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/dev-token"))
                            .POST(HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString()
            );

            assertEquals(200, response.statusCode());
            assertTrue(response.body().contains("00000000-0000-0000-0000-000000000001"));
            assertEquals(countBefore + 1, sheetMemberRepository.count(),
                    "dev profile should grant membership on the demo sheet");
        }
    }
}
