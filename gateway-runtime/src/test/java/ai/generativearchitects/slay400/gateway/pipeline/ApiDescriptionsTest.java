package ai.generativearchitects.slay400.gateway.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The pure parts of the descriptions: addresses, forms, ETags, escaping, and what the digest of a snapshot reacts to. */
class ApiDescriptionsTest {

    private static ApiDescription api(String bundle, String version, String name, String title, String summary, String document) {
        return new ApiDescription(bundle, version, name, title,
                List.of(new ApiDescription.Operation("GET", "/" + name, Optional.ofNullable(summary))),
                document == null ? Optional.empty() : Optional.of(ServedDocument.of(document.getBytes(StandardCharsets.UTF_8))));
    }

    private static TenantDescriptions descriptions(ApiDescription... apis) {
        return TenantDescriptions.of(List.of(apis));
    }

    @Test
    void theApisAreInTheOrderOfBundleThenNameWhateverOrderTheyCameIn() {
        TenantDescriptions sorted = descriptions(api("b", "1", "z", "Z", null, "x: 1\n"), api("a", "1", "y", "Y", null, "x: 1\n"), api("a", "1", "x", "X", null, "x: 1\n"));
        assertThat(sorted.apis()).extracting(a -> a.bundle() + "/" + a.name()).containsExactly("a/x", "a/y", "b/z");
        assertThat(descriptions(api("a", "1", "x", "X", null, "x: 1\n"), api("b", "1", "z", "Z", null, "x: 1\n")).digest())
                .isEqualTo(descriptions(api("b", "1", "z", "Z", null, "x: 1\n"), api("a", "1", "x", "X", null, "x: 1\n")).digest());
    }

    @Test
    void theDigestChangesWithAnythingTheListingOrADocumentSays() {
        String base = descriptions(api("a", "1", "x", "X", "S", "x: 1\n")).digest();
        for (ApiDescription changed : List.of(api("b", "1", "x", "X", "S", "x: 1\n"), api("a", "2", "x", "X", "S", "x: 1\n"), api("a", "1", "y", "X", "S", "x: 1\n"),
                api("a", "1", "x", "Y", "S", "x: 1\n"), api("a", "1", "x", "X", "T", "x: 1\n"), api("a", "1", "x", "X", null, "x: 1\n"),
                api("a", "1", "x", "X", "", "x: 1\n"), api("a", "1", "x", "X", "S", "x: 2\n"), api("a", "1", "x", "X", "S", null))) {
            assertThat(descriptions(changed).digest()).isNotEqualTo(base);
        }
        assertThat(descriptions(api("a", "1", "x", "X", "S", "x: 1\n")).digest()).isEqualTo(base);
        // Two APIs are not one that holds the texts of both.
        assertThat(descriptions(api("a", "1", "x", "X", null, "x: 1\n"), api("a", "1", "y", "Y", null, "x: 1\n")).digest())
                .isNotEqualTo(descriptions(api("a", "1", "xy", "XY", null, "x: 1\n")).digest());
    }

    @Test
    void anAddressIsTheListingOrTheDocumentOfAnApiTheSnapshotHasAndNothingElse() {
        TenantDescriptions d = descriptions(api("shop", "1", "orders", "Orders", null, "x: 1\n"), api("shop", "1", "nodoc", "No document", null, null));
        assertThat(ApiDescriptions.target("/openapi", d)).isInstanceOf(ApiDescriptions.ListingTarget.class);
        assertThat(ApiDescriptions.target("/openapi/shop/orders.yaml", d)).isInstanceOfSatisfying(ApiDescriptions.DocumentTarget.class,
                target -> assertThat(target.api().name()).isEqualTo("orders"));
        assertThat(ApiDescriptions.target("/openapi/shop/orders%2Eyaml", d)).isInstanceOf(ApiDescriptions.UnknownTarget.class);
        assertThat(ApiDescriptions.target("/openapi/%73hop/%6frders.yaml", d)).isInstanceOf(ApiDescriptions.DocumentTarget.class);
        for (String unknown : List.of("/openapi/", "/openapi/shop", "/openapi/shop/orders", "/openapi/shop/orders.yaml/", "/openapi/shop/nodoc.yaml", "/openapi/shop/x.yaml",
                "/openapi/other/orders.yaml", "/openapi/shop/.yaml", "/openapi/%zz/orders.yaml", "/openapi/shop/orders%.yaml", "/openapi/a/b/c.yaml", "/openapi//orders.yaml")) {
            assertThat(ApiDescriptions.target(unknown, d)).as(unknown).isInstanceOf(ApiDescriptions.UnknownTarget.class);
        }
    }

    @Test
    void aPercentEscapeIsDecodedOnceAsUtf8OrTheSegmentIsRefused() {
        assertThat(ApiDescriptions.decode("plain-1.2_~")).contains("plain-1.2_~");
        assertThat(ApiDescriptions.decode("a%20b")).contains("a b");
        assertThat(ApiDescriptions.decode("%C3%A9")).contains("é");
        assertThat(ApiDescriptions.decode("é")).contains("é");
        assertThat(ApiDescriptions.decode("%F0%9F%98%80")).contains("😀");
        assertThat(ApiDescriptions.decode("😀")).contains("😀");
        assertThat(ApiDescriptions.decode("%2541")).contains("%41");
        assertThat(ApiDescriptions.decode("a+b")).contains("a+b");
        for (String invalid : List.of("%", "%4", "%zz", "%g1", "a%", "%C3", "%ff", "%C3%28")) {
            assertThat(ApiDescriptions.decode(invalid)).as(invalid).isEmpty();
        }
    }

    @Test
    void theReservedAddressIsRecognisedAfterDecodingItsFirstSegment() {
        for (String reserved : List.of("/openapi", "/openapi/", "/openapi/x/y.yaml", "/%6Fpenapi", "/openap%69/x")) {
            assertThat(ReservedSegments.isReservedAddress(reserved)).as(reserved).isTrue();
        }
        for (String other : List.of("", "/", "/openapis", "/Openapi", "/x/openapi", "/%4Fpenapi", "/%zz", "/openapi.json")) {
            assertThat(ReservedSegments.isReservedAddress(other)).as(other).isFalse();
        }
    }

    @Test
    void theLinksPercentEncodeWhatIsNotUnreservedAndTheAddressDecodesThemBack() {
        ApiDescription odd = api("my bundle", "1", "a/b", "T", null, "x: 1\n");
        String address = ApiDescriptions.documentAddress("acme", "test", odd);
        assertThat(address).isEqualTo("/acme/test/openapi/my%20bundle/a%2Fb.yaml");
        // The slash in the name stays inside its segment, and the name is found again.
        assertThat(ApiDescriptions.target(address.substring("/acme/test".length()), descriptions(odd))).isInstanceOf(ApiDescriptions.DocumentTarget.class);
    }

    @Test
    void theHtmlEscapesEveryTextAndHasNothingToRunOrFetch() {
        ApiDescription hostile = new ApiDescription("<b>&", "\"1\"", "x", "<script>alert(1)</script>", List.of(new ApiDescription.Operation("GET", "/<x>", Optional.of("'&\""))),
                Optional.of(ServedDocument.of("a: 1\n".getBytes(StandardCharsets.UTF_8))));
        String page = new String(ApiDescriptions.html(ApiDescriptions.listing("t<", "e&", descriptions(hostile))), StandardCharsets.UTF_8);
        assertThat(page).contains("<title>APIs of t&lt; / e&amp;</title>", "<h2>&lt;script&gt;alert(1)&lt;/script&gt;</h2>", "bundle &lt;b&gt;&amp; &quot;1&quot;",
                "<code>GET /t&lt;/e&amp;/&lt;x&gt;</code> &#39;&amp;&quot;");
        assertThat(page).doesNotContain("<script", "<b>");
        String empty = new String(ApiDescriptions.html(ApiDescriptions.listing("t", "e", descriptions())), StandardCharsets.UTF_8);
        assertThat(empty).contains("<p>No API is served here.</p>");
        assertThat(new String(ApiDescriptions.json(ApiDescriptions.listing("t", "e", descriptions())), StandardCharsets.UTF_8))
                .isEqualTo("{\n  \"tenant\": \"t\",\n  \"environment\": \"e\",\n  \"apis\": []\n}\n");
    }

    @Test
    void anApiWithoutADocumentIsListedWithoutAnAddressForIt() {
        TenantDescriptions d = descriptions(api("shop", "1", "nodoc", "No document", null, null));
        ApiDescriptions.Listing listing = ApiDescriptions.listing("t", "e", d);
        assertThat(listing.apis().get(0).document()).isEmpty();
        assertThat(new String(ApiDescriptions.json(listing), StandardCharsets.UTF_8)).doesNotContain("\"document\"");
        assertThat(new String(ApiDescriptions.html(listing), StandardCharsets.UTF_8)).doesNotContain("<a ");
    }

    @Test
    void anEtagIsOfTheSnapshotAndOfWhatIsAskedFor() {
        TenantDescriptions one = descriptions(api("a", "1", "x", "X", null, "x: 1\n"));
        TenantDescriptions other = descriptions(api("a", "1", "x", "X", null, "x: 2\n"));
        String etag = ApiDescriptions.etag(one, "t", "e", "json");
        assertThat(etag).matches("\"[0-9a-f]{32}\"").isEqualTo(ApiDescriptions.etag(one, "t", "e", "json"));
        assertThat(List.of(etag, ApiDescriptions.etag(other, "t", "e", "json"), ApiDescriptions.etag(one, "u", "e", "json"), ApiDescriptions.etag(one, "t", "f", "json"),
                ApiDescriptions.etag(one, "t", "e", "html"), ApiDescriptions.etag(one, "t", "e", "document:a/x"))).doesNotHaveDuplicates();
        // The parts do not run together: tenant "t" environment "ef" is not tenant "te" environment "f".
        assertThat(ApiDescriptions.etag(one, "t", "ef", "json")).isNotEqualTo(ApiDescriptions.etag(one, "te", "f", "json"));
    }

    @Test
    void aConditionalRequestIsSatisfiedByTheEtagWeakOrStrongInAListOrByAStar() {
        String etag = "\"abc\"";
        assertThat(ApiDescriptions.notModified(List.of(), etag)).isFalse();
        assertThat(ApiDescriptions.notModified(List.of("\"abc\""), etag)).isTrue();
        assertThat(ApiDescriptions.notModified(List.of("W/\"abc\""), etag)).isTrue();
        assertThat(ApiDescriptions.notModified(List.of("\"x\" , W/\"abc\""), etag)).isTrue();
        assertThat(ApiDescriptions.notModified(List.of("\"x\"", "\"abc\""), etag)).isTrue();
        assertThat(ApiDescriptions.notModified(List.of("*"), etag)).isTrue();
        assertThat(ApiDescriptions.notModified(List.of("\"abcd\"", "abc", "\"ABC\"", ""), etag)).isFalse();
    }

    @Test
    void aHeaderIsFoundByNameInAnyLetterCaseWithAllItsValues() {
        Map<String, List<String>> headers = Map.of("accept", List.of("a"), "ACCEPT", List.of("b", "c"), "Other", List.of("d"));
        assertThat(ApiDescriptions.header(headers, "Accept")).containsExactlyInAnyOrder("a", "b", "c");
        assertThat(ApiDescriptions.header(headers, "Missing")).isEmpty();
    }
}
