package ai.generativearchitects.slay400.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.load.GatewayLoader;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.gateway.load.Started;
import ai.generativearchitects.slay400.tasks.BundleRequest;
import ai.generativearchitects.slay400.tasks.TaskResult;
import ai.generativearchitects.slay400.tasks.Tasks;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The record of a refused reload that the logs reference shows (kickoff 15, Part B), recorded from a run: a second file of the
 * bundle {@code sample} beside the first, in the folder a tenant serves. Fails when the committed file is not what the gateway
 * writes; with {@code -Dslay400.docs.write=true} writes it. The one substitution, so that a recording is the same at every run:
 * the time.
 */
class LogsReferenceTest {

    private static final Path RECORD = Path.of("..", "docs", "examples", "reference", "logs", "refused-reload.json");

    @TempDir
    Path dir;

    private void pack(String version) {
        TaskResult result = new Tasks(dir).bundle(Fixtures.root().resolve("shop"),
                new BundleRequest("sample", version, dir.resolve("bundles/sample-" + version + ".rpgapi"), Optional.empty(), Optional.empty()));
        assertThat(result.hasError()).as(result.diagnostics().toString()).isFalse();
    }

    @Test
    void theRecordOfARefusedReloadIsTheOneTheReferenceShows() throws IOException {
        Files.createDirectories(dir.resolve("bundles"));
        pack("1");
        Path config = Fixtures.write(dir, "gateway.yaml",
                "tenants:\n  acme:\n    bundles: [./bundles]\n    environments:\n      test: { code: T0001, backend: mock }\n");
        StartResult result = GatewayLoader.load(config, name -> null, line -> { });
        Started started = result.started().orElseThrow();
        String written;
        try (LogCapture log = new LogCapture("slay400.gateway")) {
            pack("2");
            started.reloader().poll();
            started.reloader().poll();
            assertThat(log.lines()).hasSize(1);
            written = log.lines().get(0).json().replaceFirst("\"time\":\"[^\"]*\"", "\"time\":\"2026-12-07T10:00:00.000Z\"") + "\n";
        } finally {
            started.close();
        }
        if (Boolean.getBoolean("slay400.docs.write")) {
            Files.createDirectories(RECORD.getParent());
            Files.writeString(RECORD, written, StandardCharsets.UTF_8);
            return;
        }
        assertThat(written).isEqualTo(Files.readString(RECORD, StandardCharsets.UTF_8));
    }
}
