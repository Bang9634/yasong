package com.bang9634.yasongmuseum.common.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Checks list parameter validation through the full application stack.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaginationHttpIntegrationTest {

    @DynamicPropertySource
    static void bindToLoopback(DynamicPropertyRegistry properties) {
        properties.add("server.address", () -> "127.0.0.1");
    }

    @Value("${local.server.port}")
    int port;

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> get(String pathAndQuery) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + pathAndQuery)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void validListRequestsSucceed() throws Exception {
        assertEquals(200, get("/api/collections").statusCode());
        assertEquals(200, get("/api/collections?page=1&limit=100").statusCode());
        assertEquals(200, get("/api/notices?page=1&limit=100").statusCode());
        assertEquals(200, get("/api/notices?page=100000&limit=100").statusCode());
        assertEquals(200, get("/api/collections?page=100000&limit=100").statusCode());
        assertEquals(200, get("/api/collections/random?count=20").statusCode());
    }

    @Test
    void outOfRangeListParametersReturnBadRequest() throws Exception {
        for (String path : new String[] {
                "/api/collections?limit=101",
                "/api/collections?limit=0",
                "/api/collections?page=0",
                "/api/collections?page=100001",
                "/api/collections?page=21474838&limit=100",
                "/api/notices?page=2147483647&limit=100",
                "/api/notices?limit=101",
                "/api/notices?limit=1000",
                "/api/collections/random?count=0",
                "/api/photos?page=abc"}) {
            HttpResponse<String> response = get(path);
            assertEquals(400, response.statusCode(), path);
            assertTrue(response.body().contains("\"error\":\"Validation Failed\""), path + " -> " + response.body());
        }
    }
}
