package ai.generativearchitects.slay400.gateway.server;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.Fixtures;
import ai.generativearchitects.slay400.tasks.BundleRequest;
import ai.generativearchitects.slay400.tasks.TaskResult;
import ai.generativearchitects.slay400.tasks.Tasks;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every line the running gateway writes, on either stream, is one JSON line (kickoff 11, A2). The real {@code Main} runs in a
 * child JVM. One test, on every system, drives a start, calls of every outcome, refusals of the listener of every kind, a
 * reload and a refused reload, ends the process, then parses every line of standard output and standard error. The other, where
 * there is a SIGTERM, drives the orderly stop and parses its lines too (kickoff 13).
 */
class OneVoiceTest {

    @TempDir
    Path dir;

    /** The gateway in a child JVM, serving the shop bundle from {@code bundles/}, and the files its streams go to. */
    private record Child(Process process, int[] ports, Path bundles, Path out, Path err) {
    }

    private Child startGateway() throws IOException {
        Path bundles = Files.createDirectories(dir.resolve("bundles"));
        Fixtures.bundle(bundles, "shop");
        int[] ports = ServerFixture.freePorts(2);
        Files.writeString(dir.resolve("config.yaml"), "server: { port: " + ports[0] + " }\nmanagement: { port: " + ports[1] + " }\nreload:\n  intervalSeconds: 1\n"
                + "tenants:\n  acme:\n    bundles: [./bundles]\n    environments:\n      test: { code: T0001, backend: mock }\n");
        Path out = dir.resolve("stdout.log");
        Path err = dir.resolve("stderr.log");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", System.getProperty("java.class.path"),
                Main.class.getName(), "run", "--config", dir.resolve("config.yaml").toString())
                .redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        return new Child(process, ports, bundles, out, err);
    }

    @Test
    void noLineOfTheRunningGatewayFailsToParseAsJson() throws Exception {
        Path next = bundle("1.1.0");
        Child child = startGateway();
        Process gateway = child.process();
        int[] ports = child.ports();
        Path bundles = child.bundles();
        Path out = child.out();
        Path err = child.err();
        try {
            awaitLine(out, "\"event\":\"started\"");
            // Calls of every outcome, a hostile path among them.
            for (String path : List.of("/acme/test/orders/1001/status", "/acme/test/orders/9999/status", "/acme/test/orders/4/status", "/acme/test/orders/6/status",
                    "/acme/test/orders/7/status", "/nowhere/x", "/acme/test/%0A%22%7D%7B%22level%22:%22error%22", "/health/live", "/health/ready")) {
                send(ports[0], "GET " + path + " HTTP/1.1\r\nHost: x\r\nX-Correlation-Id: \"}{\r\nConnection: close\r\n\r\n");
            }
            send(ports[0], "DELETE /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            send(ports[0], "POST /acme/test/items/ABC12345/quantity?warehouse=W01 HTTP/1.1\r\nHost: x\r\nX-Channel: WEB\r\nContent-Type: application/json\r\n"
                    + "Content-Length: 5\r\nConnection: close\r\n\r\n{\"q\":");
            send(ports[1], "GET /metrics HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            // What the listener refuses by itself.
            send(ports[0], "POST /acme/test/items/ABC12345/quantity HTTP/1.1\r\nHost: x\r\nContent-Length: " + (ServerLimits.DEFAULTS.maxPayloadBytes() + 1)
                    + "\r\nConnection: close\r\n\r\n");
            send(ports[0], "GET /acme/test/" + "a".repeat(9000) + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n");
            send(ports[0], "GET /acme/test/orders/1001/status HTTP/1.1\r\nHost: x\r\nX-Big: " + "a".repeat(70000) + "\r\nConnection: close\r\n\r\n");
            send(ports[0], "NOT A REQUEST\r\n\r\n");
            // A reload, then a refused reload.
            Files.copy(next, bundles.resolve("shop-1.1.0.rpgapi.part"));
            Files.move(bundles.resolve("shop-1.1.0.rpgapi.part"), bundles.resolve("shop-1.0.0.rpgapi"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            awaitLine(out, "\"event\":\"reloaded\"");
            Files.writeString(bundles.resolve("broken.rpgapi"), "not a bundle");
            awaitLine(err, "cannot be served");
            for (String status : List.of("\"status\":422", "\"status\":413", "\"status\":414")) {
                awaitLine(out, status);
            }
        } finally {
            // SIGTERM where there is one; on Windows the process ends at once.
            gateway.destroy();
            assertThat(gateway.waitFor(30, TimeUnit.SECONDS)).isTrue();
        }
        String stdout = jsonLines(out);
        String stderr = jsonLines(err);
        assertThat(stdout).contains("\"event\":\"started\"").contains("\"event\":\"reloaded\"").contains("\"status\":422").contains("\"status\":413")
                .contains("\"status\":414");
        assertThat(stderr).contains("\"logger\":\"io.helidon.").contains("\"level\":\"warning\",\"logger\":\"slay400.gateway\"")
                .doesNotContain("There is no Helidon logging implementation");
        // Nothing of the hostile request reached a line as a value.
        assertThat(stdout + stderr).doesNotContain("\"level\":\"error\",\"x\"").doesNotContain("%0A%22");
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows has no SIGTERM: Process.destroy ends the process at once, and no shutdown hook runs")
    void aStopOnSigtermIsOrderlyAndItsLinesAreJsonToo() throws Exception {
        Child child = startGateway();
        Process gateway = child.process();
        int[] ports = child.ports();
        Path out = child.out();
        try {
            awaitLine(out, "\"event\":\"started\"");
            // The first request of a new JVM is slow: not the one to measure the stop with.
            assertThat(status(ports[0], "/acme/test/orders/1001/status")).isEqualTo(200);
            // The stop: a request in flight (the mock's 300 ms order), then SIGTERM, then, from the stopping line on, a probe that
            // asks /health/ready until the port closes. The gateway's hook is the one stop, so ready is never 200 again.
            java.util.concurrent.CompletableFuture<Integer> inFlight = java.util.concurrent.CompletableFuture.supplyAsync(
                    () -> status(ports[0], "/acme/test/orders/5/status"));
            awaitInFlight(ports[1]);
            gateway.destroy();
            // SIGTERM is sent; the gateway's hook runs once the JVM receives it, and writes the stopping line after clearing ready.
            awaitLine(out, "\"event\":\"stopping\"");
            List<Integer> heard = new ArrayList<>();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (gateway.isAlive() && System.nanoTime() < until) {
                int status = status(ports[1], "/health/ready");
                heard.add(status);
                if (status == -1) {
                    break;
                }
            }
            assertThat(gateway.waitFor(30, TimeUnit.SECONDS)).isTrue();
            assertThat(gateway.exitValue()).isEqualTo(143);
            assertThat(heard).as("what /health/ready answered after SIGTERM").doesNotContain(200);
            assertThat(inFlight.get(10, TimeUnit.SECONDS)).as("the request in flight").isEqualTo(200);
        } finally {
            gateway.destroyForcibly();
        }
        assertThat(jsonLines(out)).contains("\"event\":\"stopping\"").contains("\"event\":\"stopped\"");
        // Helidon's own shutdown hook is off: the gateway's hook is the one stop.
        assertThat(jsonLines(child.err())).doesNotContain("Shutdown requested by JVM shutting down");
    }

    /** Waits until the metrics of the management listener say that one request is in the pipeline. */
    private static void awaitInFlight(int management) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < until) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("127.0.0.1", management), 2000);
                socket.setSoTimeout(5000);
                socket.getOutputStream().write("GET /metrics HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                String metrics = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (metrics.lines().anyMatch("rpgapi_requests_in_flight 1"::equals)) {
                    return;
                }
            }
            Thread.sleep(5);
        }
        throw new AssertionError("the request was never seen in flight");
    }

    /** The lines of a stream of the gateway, every one of them checked to be one JSON object. */
    private static String jsonLines(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertThat(lines.stream().filter(line -> !Json.isObject(line)).toList()).as("lines of " + file.getFileName() + " that are not one JSON object").isEmpty();
        return String.join("\n", lines);
    }

    private Path bundle(String version) {
        Path target = dir.resolve("shop-" + version + ".rpgapi");
        TaskResult result = new Tasks(dir).bundle(Fixtures.root().resolve("shop"), new BundleRequest("shop", version, target, Optional.empty(), Optional.empty()));
        if (result.hasError()) {
            throw new IllegalStateException(result.diagnostics().toString());
        }
        return target;
    }

    private static void awaitLine(Path file, String text) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < until) {
            if (Files.exists(file)) {
                String written = Files.readString(file, StandardCharsets.UTF_8);
                // Whole lines only: a process ended from outside leaves a line it had not finished.
                if (written.contains(text) && written.endsWith("\n")) {
                    return;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no line with " + text + " in " + file.getFileName() + ":\n" + (Files.exists(file) ? Files.readString(file) : ""));
    }

    /** The status of a GET over a new connection, or -1 when no connection could be made or no status came back. */
    private static int status(int port, String path) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(5000);
            socket.getOutputStream().write(("GET " + path + " HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            String head = new String(socket.getInputStream().readNBytes(12), StandardCharsets.ISO_8859_1);
            return head.startsWith("HTTP/1.1 ") ? Integer.parseInt(head.substring(9, 12)) : -1;
        } catch (IOException | NumberFormatException e) {
            return -1;
        }
    }

    /** Sends the bytes as they are and reads until the server closes the connection. */
    private static void send(int port, String request) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(10000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            socket.getOutputStream().flush();
            ByteArrayOutputStream ignored = new ByteArrayOutputStream();
            InputStream in = socket.getInputStream();
            byte[] buffer = new byte[8192];
            try {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    ignored.write(buffer, 0, n);
                }
            } catch (IOException e) {
                // The server may reset the connection after it answered.
            }
        }
    }

    /** A strict check of one JSON object per line: RFC 8259, no raw control character in a string, nothing after it. */
    static final class Json {
        private final String text;
        private int at;

        private Json(String text) {
            this.text = text;
        }

        static boolean isObject(String line) {
            Json json = new Json(line);
            try {
                json.space();
                if (json.peek() != '{') {
                    return false;
                }
                json.value();
                json.space();
                return json.at == line.length();
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        private char peek() {
            if (at >= text.length()) {
                throw new IllegalArgumentException("end");
            }
            return text.charAt(at);
        }

        private void expect(char c) {
            if (peek() != c) {
                throw new IllegalArgumentException("expected " + c);
            }
            at++;
        }

        private void space() {
            while (at < text.length() && " \t".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
        }

        private void value() {
            space();
            char c = peek();
            switch (c) {
                case '{' -> object();
                case '[' -> array();
                case '"' -> string();
                case 't' -> word("true");
                case 'f' -> word("false");
                case 'n' -> word("null");
                default -> number();
            }
            space();
        }

        private void object() {
            expect('{');
            space();
            if (peek() == '}') {
                at++;
                return;
            }
            while (true) {
                space();
                string();
                space();
                expect(':');
                value();
                if (peek() == ',') {
                    at++;
                    continue;
                }
                expect('}');
                return;
            }
        }

        private void array() {
            expect('[');
            space();
            if (peek() == ']') {
                at++;
                return;
            }
            while (true) {
                value();
                if (peek() == ',') {
                    at++;
                    continue;
                }
                expect(']');
                return;
            }
        }

        private void string() {
            expect('"');
            while (true) {
                char c = peek();
                at++;
                if (c == '"') {
                    return;
                }
                if (c < 0x20) {
                    throw new IllegalArgumentException("control character");
                }
                if (c == '\\') {
                    char e = peek();
                    at++;
                    if (e == 'u') {
                        for (int i = 0; i < 4; i++) {
                            if (Character.digit(peek(), 16) < 0) {
                                throw new IllegalArgumentException("escape");
                            }
                            at++;
                        }
                    } else if ("\"\\/bfnrt".indexOf(e) < 0) {
                        throw new IllegalArgumentException("escape");
                    }
                }
            }
        }

        private void word(String word) {
            if (!text.startsWith(word, at)) {
                throw new IllegalArgumentException("word");
            }
            at += word.length();
        }

        private void number() {
            int start = at;
            if (peek() == '-') {
                at++;
            }
            while (at < text.length() && "0123456789.eE+-".indexOf(text.charAt(at)) >= 0) {
                at++;
            }
            if (at == start) {
                throw new IllegalArgumentException("value");
            }
        }
    }
}
