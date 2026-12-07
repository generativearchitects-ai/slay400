package ai.generativearchitects.slay400.gateway.load;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.log.JsonLogFormatter;
import ai.generativearchitects.slay400.gateway.log.LogRedaction;
import ai.generativearchitects.slay400.pcml.diagnostics.Diagnostic;
import ai.generativearchitects.slay400.pcml.diagnostics.Severity;
import ai.generativearchitects.slay400.pcml.model.SourceLocation;
import ai.generativearchitects.slay400.report.Report;
import ai.generativearchitects.slay400.report.TextReport;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** The record of a refusal (kickoff 15, Part B), as the formatter writes it: counts, whole diagnostics only, the bound. */
class RefusalTest {

    private static final String INTRO = "The bundles changed but cannot be served; the running set stays.";

    @TempDir
    Path dir;

    private Report report(int count) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String code = i % 3 == 0 ? "GWY030" : "GWY013";
            diagnostics.add(new Diagnostic(code, Severity.ERROR, "The route POST /items/" + i + "/quantity is served by two operations of tenant acme: "
                    + "itemqty of bundle sample (a.rpgapi) and itemqty of bundle other (b.rpgapi)", new SourceLocation("descriptor.json", i + 1, 1)));
        }
        return new Report("reload", dir, diagnostics);
    }

    /** The record as one JSON line, read back. */
    private Map<?, ?> written(Refusal.Logged logged) {
        LogRecord record = new LogRecord(Level.WARNING, logged.message());
        record.setLoggerName("slay400.gateway");
        record.setParameters(new Object[] {logged.fields()});
        String line = new JsonLogFormatter().format(record);
        assertThat(line).endsWith("}\n");
        assertThat(line.strip()).doesNotContain("\n");
        return (Map<?, ?>) new Load(LoadSettings.builder().build()).loadFromString(line);
    }

    private Path config() {
        return dir.resolve("gateway.yaml");
    }

    private List<String> diagnosticLines(Report report) {
        return report.sorted().stream().map(d -> TextReport.line(report, d)).toList();
    }

    @Test
    void oneDiagnosticReadsAsTheReportDoesWithItsCountAndItsCode() {
        Report report = report(1);
        Map<?, ?> line = written(Refusal.of(INTRO, report, config()));
        assertThat(line.get("message")).isEqualTo(INTRO + "\n" + TextReport.render(report));
        assertThat(line.get("problemCount")).isEqualTo(1);
        assertThat(line.get("problemsByCode")).isEqualTo(Map.of("GWY030", 1));
        assertThat(line.get("code")).isEqualTo("GWY030");
        assertThat(line.containsKey("truncated")).isFalse();
    }

    @Test
    void thirtyAndTwoHundredDiagnosticsAreCountedAndOnlyWholeOnesAreShown() {
        for (int count : new int[] {30, 200}) {
            Report report = report(count);
            Map<?, ?> line = written(Refusal.of(INTRO, report, config()));
            String message = (String) line.get("message");
            assertThat(message.length()).as("the bound, with %s", count).isLessThanOrEqualTo(JsonLogFormatter.MAX_MESSAGE);
            assertThat(line.containsKey("truncated")).isFalse();
            assertThat(line.containsKey("code")).as("two codes").isFalse();
            assertThat(line.get("problemCount")).isEqualTo(count);
            int sample = (count + 2) / 3;
            assertThat(line.get("problemsByCode")).isEqualTo(Map.of("GWY013", count - sample, "GWY030", sample));

            List<String> lines = new ArrayList<>(List.of(message.split("\n")));
            assertThat(lines.remove(0)).isEqualTo(INTRO);
            String closing = lines.remove(lines.size() - 1);
            assertThat(lines).isNotEmpty().isEqualTo(diagnosticLines(report).subList(0, lines.size()));
            assertThat(closing).isEqualTo((count - lines.size()) + " more problems are not shown; slay400-gateway check --config " + config() + " shows all of them.");
            // As many as fit: one more would not.
            String more = message.replace(closing, diagnosticLines(report).get(lines.size()) + "\n" + closing);
            assertThat(more.length()).isGreaterThan(JsonLogFormatter.MAX_MESSAGE - 10);
        }
    }

    @Test
    void aMessageThatRedactionMakesLongerStillFitsAndIsNotCut() {
        try (LogRedaction.Registration redaction = LogRedaction.register(text -> text.replace("acme", "<a much longer placeholder>"))) {
            Map<?, ?> line = written(Refusal.of(INTRO, report(200), config()));
            assertThat(((String) line.get("message"))).endsWith(" shows all of them.").hasSizeLessThanOrEqualTo(JsonLogFormatter.MAX_MESSAGE);
            assertThat(line.containsKey("truncated")).isFalse();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aSingleDiagnosticLongerThanTheBoundIsNotShownAndNotCut() {
        Report report = new Report("reload", dir, List.of(new Diagnostic("GWY013", Severity.ERROR, "x".repeat(5000), new SourceLocation("descriptor.json", 1, 1))));
        Map<?, ?> line = written(Refusal.of(INTRO, report, config()));
        assertThat((String) line.get("message")).isEqualTo(INTRO + "\n1 more problem is not shown; slay400-gateway check --config " + config() + " shows all of them.");
        assertThat(line.get("problemCount")).isEqualTo(1);
        assertThat(line.containsKey("truncated")).isFalse();
    }

    @Test
    void aConfigurationPathWithASpaceIsQuotedInTheCommand() {
        Path spaced = dir.resolve("my folder/gateway.yaml");
        assertThat(Refusal.of(INTRO, report(200), spaced).message()).contains("check --config \"" + spaced + "\" shows all of them.");
    }
}
