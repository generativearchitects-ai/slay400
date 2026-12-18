package ai.generativearchitects.slay400.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import ai.generativearchitects.slay400.gateway.load.GatewayLoader;
import ai.generativearchitects.slay400.gateway.load.StartResult;
import ai.generativearchitects.slay400.gateway.pipeline.ReservedSegments;
import ai.generativearchitects.slay400.pcml.diagnostics.Diagnostic;
import ai.generativearchitects.slay400.tasks.TaskResult;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code openapi} is a reserved first segment of a route (kickoff 16, decision 175): a bundle that uses it is refused with
 * {@code GWY031}, whatever the configuration says. The bundles are the invented {@code shop} fixture with one route changed.
 */
class ReservedSegmentTest {

    private static final String ORDERS = "route: /orders/{orderNumber}/status";

    @TempDir
    Path dir;

    /** A bundle of the {@code shop} fixture in which the route of the order status API is another one. */
    private Path bundleWithRoute(String route) {
        return bundleWithRoute("reserved", route);
    }

    private Path bundleWithRoute(String name, String route) {
        TaskResult result = Fixtures.variant(dir, name, ORDERS, "route: " + route);
        assertThat(result.hasError()).as(result.diagnostics().toString()).isFalse();
        return dir.resolve(name + "-1.0.0.rpgapi");
    }

    private StartResult load(Path bundle) {
        Path config = Fixtures.write(dir, "gateway.yaml", Fixtures.SHOP_CONFIG.replace("./shop-1.0.0.rpgapi", "./" + bundle.getFileName()));
        StartResult result = GatewayLoader.load(config, name -> null, line -> { });
        result.started().ifPresent(started -> started.close());
        return result;
    }

    @Test
    void onlyAWholeLiteralFirstSegmentInTheLetterCaseOfTheRoutesIsReserved() {
        for (String reserved : List.of("/openapi", "/openapi/", "/openapi/orders/{orderNumber}/status", "/openapi/{a}", "openapi/x")) {
            assertThat(ReservedSegments.beginsWithReserved(reserved)).as(reserved).isTrue();
        }
        for (String free : List.of("/", "", "/{name}/openapi", "/orders/openapi", "/openapi.json", "/openapi-orders/x", "/openapis", "/Openapi", "/OPENAPI/x",
                "/{openapi}/x", "/x/openapi/y")) {
            assertThat(ReservedSegments.beginsWithReserved(free)).as(free).isFalse();
        }
    }

    @Test
    void aRouteThatBeginsWithOpenapiRefusesTheStartAndSaysWhoAndWhere() {
        StartResult result = load(bundleWithRoute("/openapi/orders/{orderNumber}/status"));
        assertThat(result.started()).isEmpty();
        assertThat(result.diagnostics()).hasSize(1);
        Diagnostic refusal = result.diagnostics().get(0);
        assertThat(refusal.code()).isEqualTo("GWY031");
        assertThat(refusal.message()).isEqualTo("The operation ordstatus of bundle reserved (reserved-1.0.0.rpgapi) has the route GET "
                + "/openapi/orders/{orderNumber}/status, which begins with the segment openapi: the gateway keeps this address for itself, "
                + "for the descriptions of its APIs. Change the route in the overlay of the API and pack the bundle again");
        assertThat(refusal.location()).isNotNull();
    }

    @Test
    void theRouteOpenapiAloneIsRefusedToo() {
        StartResult result = load(bundleWithRoute("/openapi"));
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsExactly("GWY031");
    }

    @Test
    void whatSwitchIsAskedForMakesNoDifference() {
        // The key of the switch comes with the addresses; the refusal does not depend on it, and a configuration that turns the
        // addresses off is refused the same way. Here, the default is enough: no key of a switch exists yet to test with.
        assertThat(load(bundleWithRoute("/openapi/x/{orderNumber}")).diagnostics()).extracting(Diagnostic::code).containsExactly("GWY031");
    }

    @Test
    void aPlaceholderAsFirstSegmentAndTheNearMissesAreNotRefused() {
        List<String> routes = List.of("/{orderNumber}/status", "/openapi-orders/{orderNumber}/status", "/orders/openapi/{orderNumber}",
                "/openapi.json/{orderNumber}", "/Openapi/{orderNumber}");
        for (int i = 0; i < routes.size(); i++) {
            String route = routes.get(i);
            StartResult result = load(bundleWithRoute("free" + i, route));
            assertThat(result.started()).as(route + " " + result.diagnostics()).isPresent();
        }
    }

    @Test
    void aRefusedOperationIsNotAlsoAConflictOfRoutes() {
        // Two bundles whose order status route is the reserved one: each is refused once for what it is, not also for the
        // route they have in common.
        TaskResult first = Fixtures.variant(dir, "first", ORDERS, "route: /openapi/orders/{orderNumber}/status");
        TaskResult second = Fixtures.variant(dir, "second", ORDERS, "route: /openapi/orders/{orderNumber}/status");
        assertThat(first.hasError() || second.hasError()).isFalse();
        // Both define the items route as well, so that one conflict is real and still said.
        Path config = Fixtures.write(dir, "gateway.yaml", Fixtures.SHOP_CONFIG.replace("./shop-1.0.0.rpgapi", "./first-1.0.0.rpgapi\n      - ./second-1.0.0.rpgapi"));
        StartResult result = GatewayLoader.load(config, name -> null, line -> { });
        assertThat(result.diagnostics()).extracting(Diagnostic::code).containsOnly("GWY031", "GWY013");
        assertThat(result.diagnostics().stream().filter(d -> d.code().equals("GWY031"))).hasSize(2);
    }
}
