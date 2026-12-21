package ai.generativearchitects.slay400.gateway.pipeline;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * The APIs of one tenant that its bundles hold, in a fixed order (bundle name, then API name), with a digest of everything that
 * is said about them. The digest is the part of an {@code ETag} that changes when the snapshot does.
 *
 * @param apis   the APIs, sorted
 * @param digest the SHA-256, in hexadecimal, of the names, versions, titles, operations and documents of the APIs
 */
public record TenantDescriptions(List<ApiDescription> apis, String digest) {

    /** @throws NullPointerException if an argument is {@code null} */
    public TenantDescriptions {
        apis = List.copyOf(apis);
        Objects.requireNonNull(digest, "digest");
    }

    /** The descriptions of the APIs given, in the fixed order. */
    public static TenantDescriptions of(List<ApiDescription> apis) {
        List<ApiDescription> sorted = apis.stream()
                .sorted(Comparator.comparing(ApiDescription::bundle).thenComparing(ApiDescription::name)).toList();
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (ApiDescription api : sorted) {
                update(digest, api.bundle(), api.bundleVersion(), api.name(), api.title(), api.document().map(ServedDocument::digest).orElse("-"));
                for (ApiDescription.Operation operation : api.operations()) {
                    update(digest, operation.method(), operation.route(), operation.summary().orElse(""), operation.summary().isPresent() ? "s" : "n");
                }
                update(digest, "end");
            }
            return new TenantDescriptions(sorted, HexFormat.of().formatHex(digest.digest()));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One API by its bundle and its name. */
    public Optional<ApiDescription> find(String bundle, String api) {
        return apis.stream().filter(a -> a.bundle().equals(bundle) && a.name().equals(api)).findFirst();
    }

    private static void update(MessageDigest digest, String... parts) {
        for (String part : parts) {
            digest.update(part.getBytes(StandardCharsets.UTF_8));
            // A separator that no text holds, so that two lists of parts never read the same.
            digest.update((byte) 0);
        }
    }
}
