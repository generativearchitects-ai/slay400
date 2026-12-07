package ai.generativearchitects.slay400.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.load.GatewayLoader;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.pcml.diagnostics.Diagnostic;
import ai.generativearchitects.slay400.tasks.BundleRequest;
import ai.generativearchitects.slay400.tasks.TaskResult;
import ai.generativearchitects.slay400.tasks.Tasks;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Two files that hold a bundle of the same name (kickoff 15, Part A): one {@code GWY030} that names the files and versions, and
 * none of the route conflicts that follow from it. The reproduction is invented: one program, packed twice under one name.
 */
class SameBundleTest {

    private static final String TUTORIAL = "A tenant serves one version of a bundle: replace the file instead of adding one, as the tutorial \"Publish a new version\" shows";

    @TempDir
    Path dir;

    /** A bundle of one program of the {@code shop} fixture, into the folder the tenant serves. */
    private void pack(String api, String name, String version, String file) {
        try {
            Path source = Files.createTempDirectory(dir, "src-");
            Path shop = Fixtures.root().resolve("shop");
            try (var files = Files.walk(shop)) {
                for (Path from : (Iterable<Path>) files::iterator) {
                    Path relative = shop.relativize(from);
                    String text = relative.toString().replace('\\', '/');
                    if (text.startsWith("target") || (text.startsWith("apis/") && !text.startsWith("apis/" + api))) {
                        continue;
                    }
                    Path to = source.resolve(relative.toString());
                    if (Files.isDirectory(from)) {
                        Files.createDirectories(to);
                    } else {
                        Files.copy(from, to);
                    }
                }
            }
            Path target = dir.resolve("bundles/" + file);
            Files.createDirectories(target.getParent());
            TaskResult result = new Tasks(dir).bundle(source, new BundleRequest(name, version, target, Optional.empty(), Optional.empty()));
            assertThat(result.hasError()).as(result.diagnostics().toString()).isFalse();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private StartResult load(String... entries) {
        String list = entries.length == 0 ? "./bundles" : String.join(", ", entries);
        Path config = Fixtures.write(dir, "gateway.yaml",
                "tenants:\n  acme:\n    bundles: [" + list + "]\n    environments:\n      test: { code: T0001, backend: mock }\n");
        StartResult result = GatewayLoader.load(config, name -> null, line -> { });
        result.started().ifPresent(started -> started.close());
        return result;
    }

    private static List<String> messages(StartResult result, String code) {
        return result.diagnostics().stream().filter(d -> d.code().equals(code)).map(Diagnostic::message).toList();
    }

    @Test
    void twoVersionsOfOneBundleAreSaidOnceAndNoRouteConflict() {
        pack("ORDSTATUS", "sample", "1", "sample-1.rpgapi");
        pack("ORDSTATUS", "sample", "2", "sample-2.rpgapi");
        StartResult result = load();
        assertThat(result.started()).isEmpty();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY030");
        assertThat(result.diagnostics().get(0).message())
                .isEqualTo("2 files of tenant acme hold the bundle sample: sample-1.rpgapi (version 1) and sample-2.rpgapi (version 2). " + TUTORIAL);
        assertThat(result.diagnostics().get(0).location().file()).endsWith("gateway.yaml");
    }

    @Test
    void theSameVersionTwiceIsSaidTheSameWay() throws IOException {
        pack("ORDSTATUS", "sample", "1", "sample-1.rpgapi");
        Files.copy(dir.resolve("bundles/sample-1.rpgapi"), dir.resolve("bundles/again.rpgapi"));
        StartResult result = load();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY030");
        assertThat(result.diagnostics().get(0).message()).contains("again.rpgapi (version 1) and sample-1.rpgapi (version 1)");
    }

    @Test
    void threeFilesAreOneDiagnostic() {
        pack("ORDSTATUS", "sample", "1", "a.rpgapi");
        pack("ORDSTATUS", "sample", "2", "b.rpgapi");
        pack("ORDSTATUS", "sample", "3", "c.rpgapi");
        StartResult result = load();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY030");
        assertThat(result.diagnostics().get(0).message()).startsWith("3 files of tenant acme hold the bundle sample: a.rpgapi (version 1), b.rpgapi (version 2) and c.rpgapi (version 3). ");
    }

    @Test
    void twoDifferentBundlesWithOneRouteInCommonStayGwy013AndNameBundlesAndFiles() {
        pack("ORDSTATUS", "first", "1", "first.rpgapi");
        pack("ORDSTATUS", "second", "1", "second.rpgapi");
        StartResult result = load();
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY013");
        assertThat(result.diagnostics().get(0).message()).isEqualTo("The route GET /orders/{orderNumber}/status is served by two operations of tenant acme: "
                + "ordstatus of bundle first (first.rpgapi) and ordstatus of bundle second (second.rpgapi)");
    }

    @Test
    void aThirdBundleThatConflictsWithBothVersionsIsOneGwy013BesideTheGwy030() {
        pack("ORDSTATUS", "sample", "1", "a.rpgapi");
        pack("ORDSTATUS", "sample", "2", "b.rpgapi");
        pack("ORDSTATUS", "other", "1", "c.rpgapi");
        StartResult result = load();
        assertThat(messages(result, "GWY030")).hasSize(1);
        assertThat(messages(result, "GWY013")).singleElement().asString().contains("bundle sample (a.rpgapi)").contains("bundle other (c.rpgapi)");
        assertThat(result.diagnostics()).hasSize(2);
    }

    @Test
    void twoFilesOfOneNameInDifferentFoldersWithTheSameFileNameAreToldApartByTheirPaths() throws IOException {
        pack("ORDSTATUS", "sample", "1", "x/sample.rpgapi");
        pack("ORDSTATUS", "sample", "2", "y/sample.rpgapi");
        StartResult result = load("./bundles/x", "./bundles/y");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY030");
        assertThat(result.diagnostics().get(0).message()).contains(dir.resolve("bundles/x/sample.rpgapi") + " (version 1)")
                .contains(dir.resolve("bundles/y/sample.rpgapi") + " (version 2)");
    }

    @Test
    void oneFileNamedByTwoEntriesIsSaidAsSuch() {
        pack("ORDSTATUS", "sample", "1", "sample.rpgapi");
        StartResult result = load("./bundles", "./bundles/sample.rpgapi");
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY030");
        assertThat(result.diagnostics().get(0).message())
                .startsWith("The bundle sample of tenant acme is listed more than once: sample.rpgapi (version 1) is named by 2 entries of bundles.");
    }

    @Test
    void twoFilesOfOneNameWithNoRouteInCommonAreServedAsBefore() {
        pack("ORDSTATUS", "sample", "1", "a.rpgapi");
        pack("ITEMQTY", "sample", "2", "b.rpgapi");
        StartResult result = load();
        assertThat(result.diagnostics()).isEmpty();
        assertThat(result.started()).isPresent();
    }
}
