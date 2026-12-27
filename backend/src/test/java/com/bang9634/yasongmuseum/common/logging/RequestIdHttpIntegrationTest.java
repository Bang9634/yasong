package com.bang9634.yasongmuseum.common.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Checks that the request id is assigned before security handling and appears in log lines.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RequestIdHttpIntegrationTest {

    @DynamicPropertySource
    static void bindToLoopback(DynamicPropertyRegistry properties) {
        properties.add("server.address", () -> "127.0.0.1");
    }

    @Value("${local.server.port}")
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> get(String path, String requestId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET();
        if (requestId != null) {
            builder.header(RequestIdFilter.HEADER, requestId);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void publicAndRejectedRequestsBothCarryRequestId() throws Exception {
        HttpResponse<String> publicResponse = get("/api/collections", null);
        HttpResponse<String> rejected = get("/api/management/collections", null);

        assertThat(publicResponse.statusCode()).isEqualTo(200);
        assertThat(publicResponse.headers().firstValue(RequestIdFilter.HEADER)).isPresent();
        assertThat(rejected.statusCode()).isIn(401, 403);
        assertThat(rejected.headers().firstValue(RequestIdFilter.HEADER)).isPresent();
    }

    @Test
    void wellFormedIncomingIdIsEchoedAndWrittenToLogLines(CapturedOutput output) throws Exception {
        String requestId = "trace-test-0123456789";

        HttpResponse<String> response = get("/api/collections?limit=0", requestId);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.headers().firstValue(RequestIdFilter.HEADER)).contains(requestId);
        assertThat(output.getAll()).contains("[" + requestId + "]");
    }
}
