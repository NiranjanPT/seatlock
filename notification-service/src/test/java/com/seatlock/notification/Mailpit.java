package com.seatlock.notification;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Reads what Mailpit received, through its HTTP API ({@code /api/v1}). */
public class Mailpit {

    /** One received email. */
    public record Email(String id, String subject, String html) {
    }

    private final String baseUrl;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();

    public Mailpit(String host, int port) {
        this.baseUrl = "http://" + host + ":" + port + "/api/v1";
    }

    /** Every email sent to {@code address}, newest first, with its HTML body. */
    @SuppressWarnings("unchecked")
    public List<Email> emailsTo(String address) {
        Map<String, Object> result = get("/search?query=" + URLEncoder.encode("to:\"" + address + "\"",
                StandardCharsets.UTF_8));
        List<Map<String, Object>> messages = (List<Map<String, Object>>) result.get("messages");
        return messages.stream().map(summary -> {
            String id = (String) summary.get("ID");
            Map<String, Object> message = get("/message/" + id);
            return new Email(id, (String) message.get("Subject"), (String) message.get("HTML"));
        }).toList();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> get(String path) {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(baseUrl + path)).GET()
                    .build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Mailpit " + path + " answered " + response.statusCode());
            }
            return json.readValue(response.body(), Map.class);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
