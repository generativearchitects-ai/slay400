package ai.generativearchitects.slay400.gateway.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The build as the manifest of a jar says it: invented jars, nothing from this repository's own build. */
class BuildInfoTest {

    @TempDir
    Path dir;

    private URL classIn(String revisionAttribute, String revision) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (revisionAttribute != null) {
            manifest.getMainAttributes().putValue(revisionAttribute, revision);
        }
        Path jar = dir.resolve("gateway-" + System.nanoTime() + ".jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream jarOut = new JarOutputStream(out, manifest)) {
            jarOut.putNextEntry(new JarEntry("invented/Main.class"));
            jarOut.write(new byte[] {1});
            jarOut.closeEntry();
        }
        return URI.create("jar:" + jar.toUri() + "!/invented/Main.class").toURL();
    }

    @Test
    void theRevisionOfTheManifestOfTheJarAndTheVersionGivenAreTheBuild() throws IOException {
        assertThat(BuildInfo.of("1.2.3", classIn("Implementation-Revision", "0123abcd"))).isEqualTo(new BuildInfo("1.2.3", "0123abcd"));
    }

    @Test
    void aJarWithoutTheAttributeOrWithAnEmptyOneHasNoRevision() throws IOException {
        assertThat(BuildInfo.of("1.2.3", classIn(null, null))).isEqualTo(new BuildInfo("1.2.3", "unknown"));
        assertThat(BuildInfo.of("1.2.3", classIn("Implementation-Revision", " "))).isEqualTo(new BuildInfo("1.2.3", "unknown"));
        assertThat(BuildInfo.of("1.2.3", classIn("Implementation-Other", "0123abcd"))).isEqualTo(new BuildInfo("1.2.3", "unknown"));
    }

    @Test
    void aVersionThatIsMissingOrBlankIsUnknown() throws IOException {
        URL location = classIn("Implementation-Revision", "0123abcd");
        assertThat(BuildInfo.of(null, location)).isEqualTo(new BuildInfo("unknown", "0123abcd"));
        assertThat(BuildInfo.of("  ", location)).isEqualTo(new BuildInfo("unknown", "0123abcd"));
    }

    @Test
    void whatIsNotInAJarHasNoRevision() throws IOException {
        assertThat(BuildInfo.of("1.0", null)).isEqualTo(new BuildInfo("1.0", "unknown"));
        assertThat(BuildInfo.of("1.0", dir.toUri().toURL())).isEqualTo(new BuildInfo("1.0", "unknown"));
        // A jar address without the part after the jar, and a jar that is not there: unknown, never an exception.
        assertThat(BuildInfo.of("1.0", URI.create("jar:" + dir.resolve("nothing.jar").toUri() + "!/invented/Main.class").toURL()))
                .isEqualTo(new BuildInfo("1.0", "unknown"));
    }
}
