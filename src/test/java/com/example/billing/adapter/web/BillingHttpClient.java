package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared HTTP client and fixture helpers for end-to-end Spring Boot integration tests.
 */
final class BillingHttpClient {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final int port;

    BillingHttpClient(int port) {
        this.port = port;
    }

    Reply get(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .GET()
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    Reply post(String path, String jsonBody) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        HttpResponse<String> response = CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), JSON.readTree(response.body()));
    }

    String createPlan(String prefix, String cycle, String basePrice, long included, String overage) throws Exception {
        String code = prefix + "_" + suffix();
        Reply reply = post("/api/plans", "{\"code\":\"" + code + "\",\"name\":\"Plan " + code + "\","
                + "\"tier\":\"GROWTH\",\"cycle\":\"" + cycle + "\",\"basePrice\":\"" + basePrice + "\","
                + "\"includedUnits\":" + included + ",\"overageUnitPrice\":\"" + overage + "\"}");
        assertEquals(201, reply.status());
        return code;
    }

    String createAccount(String prefix) throws Exception {
        Reply reply = post("/api/accounts",
                "{\"externalRef\":\"" + prefix + "-" + suffix() + "\",\"name\":\"Org " + prefix + "\"}");
        assertEquals(201, reply.status());
        return reply.json().get("id").asString();
    }

    static String suffix() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    record Reply(int status, JsonNode json) {
    }
}
