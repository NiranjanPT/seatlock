package com.seatlock.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.auth.api.dto.RegisterRequest;
import com.seatlock.common.web.CorrelationIds;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code LOG_FORMAT=json} (as in containers): every console line is one JSON object with exactly the agreed fields,
 * carries the request's correlation id, and contains no personal data. Its own context, because the log format is
 * chosen when the context starts (the import of {@code seatlock-logging-json.yml} from the common module).
 */
// LOG_FORMAT as a command-line argument: it must exist before config files are read, because it picks which file
// spring.config.import loads. @SpringBootTest(properties) arrive too late for that, environment variables in time.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, args = "--LOG_FORMAT=json")
@ExtendWith(OutputCaptureExtension.class)
class StructuredLoggingIT extends AbstractIntegrationTest {

    private static final List<String> ALLOWED_FIELDS =
            List.of("timestamp", "level", "service", "correlationId", "logger", "message", "exception");

    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * Logback is configured once per JVM: while an earlier IT's (cached, still open) context has initialised it with
     * the plain format, Spring Boot skips initialising it again for this context, and the JSON format would only apply
     * when this class happened to run first. Resetting the logging system before this class's context starts makes
     * the test independent of the order Failsafe runs the IT classes in. Later ITs then log JSON, which none of them
     * checks.
     */
    @BeforeAll
    static void resetLoggingSystem() {
        LoggingSystem.get(StructuredLoggingIT.class.getClassLoader()).cleanUp();
    }

    @Test
    void requestLogLinesAreJsonWithTheCorrelationIdAndNoPersonalData(CapturedOutput output) {
        String email = uniqueEmail();
        client.post().uri("/api/v1/auth/register")
                .header(CorrelationIds.HEADER, "json-log-it-1")
                .contentType(MediaType.APPLICATION_JSON)
                .body(new RegisterRequest("Priya Structured", email, PASSWORD))
                .exchange()
                .expectStatus().isCreated();

        List<Map<String, Object>> lines = jsonLines(output);
        assertThat(lines).isNotEmpty().allSatisfy(line -> {
            assertThat(ALLOWED_FIELDS).containsAll(line.keySet());
            assertThat(line).containsKeys("timestamp", "level", "service", "logger", "message")
                    .containsEntry("service", "auth-service");
        });
        assertThat(lines).anySatisfy(line -> {
            assertThat(line).containsEntry("logger", "com.seatlock.auth.access")
                    .containsEntry("correlationId", "json-log-it-1")
                    .containsEntry("level", "INFO");
            assertThat(line.get("message").toString()).matches("POST /api/v1/auth/register → 201 \\d+ ms");
        });
        assertThat(output.getAll()).doesNotContain(email).doesNotContain("Priya Structured");
    }

    @Test
    void anExceptionIsOneJsonFieldNotLinesOfText(CapturedOutput output) {
        LoggerFactory.getLogger("com.seatlock.auth.test").error("Something broke",
                new IllegalStateException("simulated failure"));

        assertThat(jsonLines(output)).anySatisfy(line -> {
            assertThat(line).containsEntry("message", "Something broke").containsEntry("level", "ERROR");
            assertThat(line.get("exception").toString())
                    .startsWith("java.lang.IllegalStateException: simulated failure");
        });
        assertThat(output.getAll().lines().filter(l -> l.startsWith("\tat "))).as("no plain stack trace lines")
                .isEmpty();
    }

    private List<Map<String, Object>> jsonLines(CapturedOutput output) {
        return output.getOut().lines()
                .filter(line -> line.startsWith("{"))
                .map(line -> json.readValue(line, new TypeReference<Map<String, Object>>() { }))
                .toList();
    }
}
