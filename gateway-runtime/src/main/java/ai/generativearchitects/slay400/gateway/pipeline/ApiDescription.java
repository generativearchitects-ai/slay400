package ai.generativearchitects.slay400.gateway.pipeline;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One API of one bundle, as the gateway describes it to a developer (kickoff 16): what the listing says and the document it
 * links to. It is part of the snapshot the routes come from, so that the two change together.
 *
 * @param bundle        the name of the bundle
 * @param bundleVersion the version of the bundle
 * @param name          the name of the API, which names its document
 * @param title         the title of the API, as its document gives it
 * @param operations    the operations of the API, in the order of its document
 * @param document      the OpenAPI document of the API; empty if the bundle holds none
 */
public record ApiDescription(String bundle, String bundleVersion, String name, String title, List<Operation> operations, Optional<ServedDocument> document) {

    /**
     * One operation of an API.
     *
     * @param method  the HTTP method
     * @param route   the route as the overlay writes it, without tenant and environment
     * @param summary the summary of the operation, if its overlay gives one
     */
    public record Operation(String method, String route, Optional<String> summary) {

        /** @throws NullPointerException if an argument is {@code null} */
        public Operation {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(route, "route");
            Objects.requireNonNull(summary, "summary");
        }
    }

    /** @throws NullPointerException if an argument is {@code null} */
    public ApiDescription {
        Objects.requireNonNull(bundle, "bundle");
        Objects.requireNonNull(bundleVersion, "bundleVersion");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(title, "title");
        operations = List.copyOf(operations);
        Objects.requireNonNull(document, "document");
    }
}
