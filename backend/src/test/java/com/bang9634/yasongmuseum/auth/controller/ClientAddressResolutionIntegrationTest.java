package com.bang9634.yasongmuseum.auth.controller;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

import com.bang9634.yasongmuseum.auth.entity.LoginLog;
import com.bang9634.yasongmuseum.auth.repository.LoginLogRepository;

/**
 * The login rate limit and login log use the address resolved by the servlet container,
 * which applies X-Forwarded-For only for connections from trusted proxies.
 * Test requests connect from 127.0.0.1.
 */
class ClientAddressResolutionIntegrationTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    static void bindToLoopback(DynamicPropertyRegistry properties) {
        properties.add("server.address", () -> "127.0.0.1");
    }

    static HttpResponse<String> failedLogin(int port, String username, String forwardedFor) throws Exception {
        String body = "{\"username\":\"" + username + "\",\"password\":\"wrong-password\"}";
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/login"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body));
        if (forwardedFor != null) {
            request.header("X-Forwarded-For", forwardedFor);
        }
        return CLIENT.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    static HttpResponse<String> login(int port, String username, String password) throws Exception {
        String body = "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/auth/login"))
            .header("Content-Type", "application/json")
            .header("X-Forwarded-For", "203.0.113.41")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    }

    static String uniqueUsername() {
        return "absent-" + UUID.randomUUID().toString().substring(0, 12);
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    class FromTrustedLocalProxy {

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry properties) {
            bindToLoopback(properties);
        }

        @Value("${local.server.port}")
        int port;

        @Autowired
        Environment environment;

        @Autowired
        LoginLogRepository loginLogs;

        @Autowired
        List<ScheduledTaskHolder> scheduledTaskHolders;

        @Test
        void expiredAttemptCleanupIsScheduled() {
            assertTrue(scheduledTaskHolders.stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .anyMatch(task -> task.toString().contains("LoginAttemptService.removeExpiredAttempts")));
        }

        @Test
        void oversizedCredentialsAreRejectedBeforeTheyAreRecorded() throws Exception {
            LocalDateTime start = LocalDateTime.now().minusSeconds(5);

            assertEquals(400, login(port, "u".repeat(51), "wrong-password").statusCode());
            assertEquals(400, login(port, uniqueUsername(), "p".repeat(129)).statusCode());
            assertNotEquals(400, login(port, "u".repeat(50), "p".repeat(128)).statusCode());

            assertEquals(1, loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                "203.0.113.41", LoginLog.LoginStatus.FAILURE, start).size());
        }

        @Test
        void onlyLoopbackIsTrustedByDefault() {
            assertEquals("127.0.0.0/8, ::1/128",
                environment.getProperty("server.tomcat.remoteip.internal-proxies"));
        }

        @Test
        void failuresAreKeyedByTheForwardedClientAddress() throws Exception {
            LocalDateTime start = LocalDateTime.now().minusSeconds(5);
            String client = "203.0.113.21";

            for (int i = 0; i < 5; i++) {
                assertNotEquals(429, failedLogin(port, uniqueUsername(), client).statusCode());
            }

            assertEquals(429, failedLogin(port, uniqueUsername(), client).statusCode());
            assertNotEquals(429, failedLogin(port, uniqueUsername(), "203.0.113.22").statusCode());
            assertNotEquals(429, failedLogin(port, uniqueUsername(), null).statusCode());
            assertEquals(5, loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                client, LoginLog.LoginStatus.FAILURE, start).size());
        }

        @Test
        void theNearestUntrustedAddressInTheChainIsUsed() throws Exception {
            LocalDateTime start = LocalDateTime.now().minusSeconds(5);
            String client = "203.0.113.31";

            for (int i = 0; i < 5; i++) {
                failedLogin(port, uniqueUsername(), "192.0.2." + i + ", " + client);
            }

            assertEquals(429, failedLogin(port, uniqueUsername(), client).statusCode());
            assertEquals(5, loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                client, LoginLog.LoginStatus.FAILURE, start).size());
        }
    }

    @Nested
    @SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
    @TestPropertySource(properties = "server.tomcat.remoteip.internal-proxies=192.0.2.250/32")
    class FromUntrustedPeer {

        @DynamicPropertySource
        static void properties(DynamicPropertyRegistry properties) {
            bindToLoopback(properties);
        }

        @Value("${local.server.port}")
        int port;

        @Autowired
        LoginLogRepository loginLogs;

        @Test
        void forwardedHeadersAreIgnoredAndTheConnectionAddressIsUsed() throws Exception {
            LocalDateTime start = LocalDateTime.now().minusSeconds(5);
            int loopbackFailuresBefore = loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                "127.0.0.1", LoginLog.LoginStatus.FAILURE, start).size();

            for (int i = 0; i < 5; i++) {
                assertNotEquals(429, failedLogin(port, uniqueUsername(), "198.51.100." + i).statusCode());
            }

            assertEquals(429, failedLogin(port, uniqueUsername(), "198.51.100.99").statusCode());
            assertEquals(429, failedLogin(port, uniqueUsername(), null).statusCode());
            assertTrue(loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                "198.51.100.0", LoginLog.LoginStatus.FAILURE, start).isEmpty());
            assertEquals(loopbackFailuresBefore + 5, loginLogs.findByIpAddressAndLoginStatusAndLoginTimeAfter(
                "127.0.0.1", LoginLog.LoginStatus.FAILURE, start).size());
        }
    }
}
