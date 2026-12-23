package ai.generativearchitects.slay400.gateway.metrics;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.Objects;
import java.util.jar.Attributes;
import java.util.jar.Manifest;

/**
 * Which gateway runs: the version and the commit it was built from, as the manifest of its jar gives them (kickoff gateway 19).
 * Both are {@code unknown} where the build does not know them, for example in a test or an IDE; the revision stays
 * {@code unknown} unless the build is given it ({@code -Dslay400.revision=<commit>}, which the release and the image builds do).
 *
 * @param version  the version, as {@code --version} prints it
 * @param revision the commit of the build, as the label {@code org.opencontainers.image.revision} of the image says
 */
public record BuildInfo(String version, String revision) {

    /** Where the build does not know. */
    public static final String UNKNOWN = "unknown";

    /** Nothing known about the build. */
    public static final BuildInfo NONE = new BuildInfo(UNKNOWN, UNKNOWN);

    /** The name of the manifest attribute that holds the commit. */
    public static final String REVISION_ATTRIBUTE = "Implementation-Revision";

    /** @throws NullPointerException if an argument is {@code null} */
    public BuildInfo {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(revision, "revision");
    }

    /**
     * The version and revision of the jar a class was loaded from, read from that jar's own manifest and from nowhere else
     * (not from a system property, an environment variable or a file path); {@link #NONE} for a class that is not in a jar.
     */
    public static BuildInfo of(Class<?> anchor) {
        Objects.requireNonNull(anchor, "anchor");
        String version = anchor.getPackage() == null ? null : anchor.getPackage().getImplementationVersion();
        return of(version, anchor.getResource(anchor.getSimpleName() + ".class"));
    }

    /** The build of the jar that {@code location}, the address of a class in it, points into; the revision is read from that jar's manifest. */
    static BuildInfo of(String version, URL location) {
        String revision = null;
        if (location != null && "jar".equals(location.getProtocol())) {
            String text = location.toString();
            int bang = text.indexOf("!/");
            if (bang > 0) {
                try {
                    URLConnection connection = new URL(text.substring(0, bang + 2) + "META-INF/MANIFEST.MF").openConnection();
                    // Not cached: the jar is not kept open by this read.
                    connection.setUseCaches(false);
                    try (InputStream in = connection.getInputStream()) {
                        revision = revision(new Manifest(in));
                    }
                } catch (IOException | RuntimeException e) {
                    revision = null;
                }
            }
        }
        return new BuildInfo(version == null || version.isBlank() ? UNKNOWN : version, revision == null ? UNKNOWN : revision);
    }

    /** The revision a manifest holds, or {@code null} if it has none or an empty one. */
    static String revision(Manifest manifest) {
        String value = manifest.getMainAttributes().getValue(new Attributes.Name(REVISION_ATTRIBUTE));
        return value == null || value.isBlank() ? null : value.strip();
    }
}
