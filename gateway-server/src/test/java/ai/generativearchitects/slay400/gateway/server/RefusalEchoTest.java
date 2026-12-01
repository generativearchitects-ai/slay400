package ai.generativearchitects.slay400.gateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.log.JsonLogFormatter;
import ai.generativearchitects.slay400.gateway.server.ServerFixture.Raw;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Nothing a caller sent comes back in a refusal (review of PR #14). The server turns on Helidon's
 * {@code errorHandling.includeEntity}, which exists to put Helidon's own message, and with it parts of the request, into its
 * answers; the gateway's direct handler answers every event type with its own body. This proves it for the bad requests whose
 * message would quote the request: each carries a marker, and on both listeners the answer is the gateway's problem body, and
 * neither the answer nor any line logged (access lines and the records of Java logging, as the running gateway writes them)
 * holds the marker.
 */
class RefusalEchoTest {

    private static final String MARKER = "MARK7319";

    @TempDir
    Path dir;

    /** Malformed requests, each with the marker where Helidon's message would quote the request. */
    static Stream<Arguments> malformed() {
        String items = "POST /acme/test/items/ABC12345/quantity?warehouse=W01 HTTP/1.1\r\nHost: x\r\nX-Channel: WEB\r\nContent-Type: application/json\r\n";
        List<Arguments> requests = List.of(
                Arguments.of("a header line without a colon", "GET /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\n" + MARKER + "\r\nConnection: close\r\n\r\n"),
                Arguments.of("a forbidden character in a header name",
                        "GET /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nX-" + MARKER + "(bad): v\r\nConnection: close\r\n\r\n"),
                Arguments.of("a forbidden character in the method", "G\"" + MARKER + "\" /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n"),
                Arguments.of("the HTTP version", "GET /acme/test/orders/1001/status HTTP/" + MARKER + "\r\nHost: x\r\nConnection: close\r\n\r\n"),
                Arguments.of("a Content-Length that is not a number", items + "Content-Length: " + MARKER + "\r\nConnection: close\r\n\r\n{}"),
                Arguments.of("a chunk size that is not a number", items + "Transfer-Encoding: chunked\r\nConnection: close\r\n\r\n" + MARKER + "\r\n{}\r\n0\r\n\r\n"));
        return Stream.of("api", "management").flatMap(listener -> requests.stream().map(r -> Arguments.of(listener, r.get()[0], r.get()[1])));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("malformed")
    void nothingTheCallerSentComesBackInTheAnswerOrInALogLine(String listener, String what, String request) throws Exception {
        List<String> records = new CopyOnWriteArrayList<>();
        JsonLogFormatter formatter = new JsonLogFormatter();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(formatter.format(record));
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        // Every record at the level of the running gateway, INFO and above, of every logger, the gateway's and Helidon's.
        handler.setLevel(Level.INFO);
        Logger root = Logger.getLogger("");
        root.addHandler(handler);
        try (ServerFixture server = new ServerFixture(dir.resolve(listener + "-" + Math.abs(what.hashCode())))) {
            Raw raw = server.raw(listener.equals("api") ? server.port : server.management, request);
            Thread.sleep(200);
            String answer = (raw.head() + "\r\n\r\n" + raw.body()).toUpperCase(Locale.ROOT);
            assertThat(raw.status()).as("the status of " + what).isBetween(400, 599);
            assertThat(raw.headers()).as("the content type of " + what).containsEntry("content-type", "application/problem+json");
            assertThat(raw.body()).as("the body of " + what).contains("\"type\":\"https://slay400.dev/problems/").contains("\"correlationId\":");
            assertThat(answer).as("the answer to " + what).doesNotContain(MARKER);
            assertThat(server.log).as("the access lines of " + what).noneMatch(line -> line.toUpperCase(Locale.ROOT).contains(MARKER));
        } finally {
            root.removeHandler(handler);
        }
        assertThat(records).as("the log records of " + what).noneMatch(line -> line.toUpperCase(Locale.ROOT).contains(MARKER));
    }
}
