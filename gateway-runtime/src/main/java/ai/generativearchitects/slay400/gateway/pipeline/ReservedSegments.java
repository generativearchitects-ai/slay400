package ai.generativearchitects.slay400.gateway.pipeline;

import java.util.Objects;

/**
 * The first segments of an address that the gateway keeps for itself (kickoff 16, decision 175). A bundle with a route that begins
 * with one of them is refused when it is loaded, whatever the configuration says: a behaviour that depended on a switch would
 * surprise whoever wrote the route.
 *
 * <p>Only a literal segment is reserved. A route that begins with a placeholder is not refused; where the placeholder would take
 * the reserved word, the gateway's own address answers.
 */
public final class ReservedSegments {

    /** The listing of the APIs, and under it their OpenAPI documents: {@code /{tenant}/{environment}/openapi}. */
    public static final String OPENAPI = "openapi";

    private ReservedSegments() {
    }

    /**
     * Whether a route begins with the literal segment {@value #OPENAPI}, as a whole segment and in that letter case, which is how
     * the gateway matches routes: {@code /openapi}, {@code /openapi/x}, not {@code /openapi.json}, {@code /Openapi} or {@code /x/openapi}.
     *
     * @param route the route of an operation, as the overlay writes it
     * @throws NullPointerException if {@code route} is {@code null}
     */
    public static boolean beginsWithReserved(String route) {
        String path = Objects.requireNonNull(route, "route");
        if (path.startsWith("/")) {
            path = path.substring(1);
        }
        int end = path.indexOf('/');
        return (end < 0 ? path : path.substring(0, end)).equals(OPENAPI);
    }
}
