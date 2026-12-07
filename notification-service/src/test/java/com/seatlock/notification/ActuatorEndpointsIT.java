package com.seatlock.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import tools.jackson.core.type.TypeReference;

/**
 * The operational endpoints Kubernetes and Prometheus depend on (P0's ActuatorEndpointsTest, now an IT because the
 * service needs Kafka, Redis and an SMTP server).
 */
class ActuatorEndpointsIT extends AbstractIntegrationTest {

    @Value("${local.server.port}")
    private int port;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void healthIsUp() throws Exception {
        HttpResponse<String> response = get("/actuator/health");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
    }

    /** Liveness never depends on an external system; readiness needs Kafka (the job) and Redis (deduplication). */
    @Test
    void livenessIsTheJvmOnlyAndReadinessIncludesKafkaAndRedis() throws Exception {
        assertThat(probeComponents("/actuator/health/liveness")).containsOnlyKeys("livenessState");
        assertThat(probeComponents("/actuator/health/readiness")).containsOnlyKeys("readinessState", "kafka", "redis");
    }

    @Test
    void theKafkaHealthComponentReportsTheCluster() throws Exception {
        Map<String, Object> kafka = probeComponents("/actuator/health/readiness").get("kafka");
        assertThat(kafka).containsEntry("status", "UP");
    }

    private Map<String, Map<String, Object>> probeComponents(String path) throws Exception {
        HttpResponse<String> response = get(path);
        assertThat(response.statusCode()).isEqualTo(200);
        Map<String, Object> body = json.readValue(response.body(), new TypeReference<Map<String, Object>>() { });
        assertThat(body).containsEntry("status", "UP");
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> components = (Map<String, Map<String, Object>>) body.get("components");
        return components;
    }

    @Test
    void prometheusShowsTheNotificationMetrics() throws Exception {
        HttpResponse<String> response = get("/actuator/prometheus");

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("application=\"notification-service\"")
                .contains("seatlock_emails_sent_total{application=\"notification-service\",type=\"confirmed\"}")
                .contains("seatlock_emails_failed_total")
                .contains("seatlock_notifications_dead_lettered_total")
                .contains("seatlock_notifications_duplicates_total");
    }

    /**
     * p95 dashboards and alerts need buckets: the shared seatlock-metrics.yml gives http.server.requests exactly our 9
     * SLO buckets (+Inf), not Micrometer's ~70 default ones.
     */
    @Test
    void httpServerRequestsHaveTheSharedLatencyBuckets() throws Exception {
        assertThat(get("/actuator/health").statusCode()).isEqualTo(200);

        String body = get("/actuator/prometheus").body();

        assertThat(body).containsPattern(bucket("0.025")).containsPattern(bucket("0.25"))
                .containsPattern(bucket("10.0")).containsPattern(bucket("\\+Inf") + "[1-9]")
                // A default histogram would start at 1 ms
                .doesNotContainPattern(bucket("0.001"));
    }

    private static String bucket(String le) {
        return "http_server_requests_seconds_bucket\\{(?=[^}]*uri=\"/actuator/health\")(?=[^}]*le=\"" + le + "\")"
                + "[^}]*} ";
    }

    private HttpResponse<String> get(String path) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
