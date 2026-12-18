package com.medflow.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class DirectoryCache {
    record Listing(List<Long> ids, long total) {}
    record Specializations(List<String> names) {}

    private final ObjectMapper mapper;
    private final String endpoint;
    private final String token;
    private final HttpClient client = HttpClient.newHttpClient();
    private volatile long retryAfter;

    DirectoryCache(ObjectMapper mapper, @Value("${CACHE_REDIS_URL:}") String endpoint,
                   @Value("${CACHE_REDIS_TOKEN:}") String token) {
        this.mapper = mapper;
        this.endpoint = endpoint;
        this.token = token;
    }

    private String key(String input) {
        return "medflow:v1:" + UUID.nameUUIDFromBytes(input.getBytes(StandardCharsets.UTF_8));
    }

    <T> T read(String input, Class<T> type) {
        return execute(input, null, type);
    }

    void write(String input, Object data) {
        execute(input, data, Void.class);
    }

    private <T> T execute(String input, Object value, Class<T> type) {
        if (!endpoint.startsWith("https://") || token.isBlank() || System.currentTimeMillis() < retryAfter) {
            return null;
        }
        try {
            var command = value == null ? List.of("GET", key(input))
                    : List.of("SET", key(input), mapper.writeValueAsString(value), "EX", "45");
            var request = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofMillis(600))
                    .header("Authorization", "Bearer " + token)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(command))).build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            var result = mapper.readTree(response.body()).path("result");
            if (response.statusCode() != 200 || result.isMissingNode()) {
                retryAfter = System.currentTimeMillis() + 30000;
            } else if (value == null && result.isTextual()) {
                return mapper.readValue(result.textValue(), type);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (java.io.IOException | RuntimeException ex) {
            // Directory reads can continue from PostgreSQL during a cache outage.
            retryAfter = System.currentTimeMillis() + 30000;
        }
        return null;
    }
}
