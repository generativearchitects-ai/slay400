package ai.generativearchitects.slay400.gateway.pipeline;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/** The change that serving makes to a document, made on its bytes: where the {@code servers} block is, and what comes out. */
class ServedDocumentTest {

    private static final String CORE = """
            openapi: "3.1.0"
            info:
              title: orders
            servers:
              - url: "/{tenant}/{environment}"
                variables:
                  tenant:
                    default: tenant
                  environment:
                    default: environment
            paths:
              "/orders":
                get:
                  summary: "servers: not a key"
            """;

    private static String served(String document, String url) {
        return new String(ServedDocument.of(document.getBytes(StandardCharsets.UTF_8)).withServer(url), StandardCharsets.UTF_8);
    }

    private static Object parse(String text) {
        return new Load(LoadSettings.builder().build()).loadFromString(text);
    }

    /** The document as parsed with its servers replaced: what the served text must say. */
    private static Object expected(String document, String url) {
        Map<Object, Object> map = new LinkedHashMap<>((Map<?, ?>) parse(document));
        map.put("servers", List.of(Map.of("url", url)));
        return map;
    }

    @Test
    void theBlockTheCoreWritesIsReplacedAndNothingElseChanges() {
        assertThat(served(CORE, "/acme/test")).isEqualTo("""
                openapi: "3.1.0"
                info:
                  title: orders
                servers:
                  - url: "/acme/test"
                paths:
                  "/orders":
                    get:
                      summary: "servers: not a key"
                """);
        assertThat(parse(served(CORE, "/acme/test"))).isEqualTo(expected(CORE, "/acme/test"));
    }

    @Test
    void theBlockIsFoundWhereverItIsAndInAnyOfTheFormsYamlHasForIt() {
        String last = "openapi: \"3.1.0\"\npaths: {}\nservers:\n  - url: x\n    description: y\n";
        assertThat(served(last, "/a/b")).isEqualTo("openapi: \"3.1.0\"\npaths: {}\nservers:\n  - url: \"/a/b\"\n");
        String flow = "openapi: \"3.1.0\"\nservers: [{url: x}, {url: y}]\npaths: {}\n";
        assertThat(served(flow, "/a/b")).isEqualTo("openapi: \"3.1.0\"\nservers:\n  - url: \"/a/b\"\npaths: {}\n");
        // A sequence may start at the first column; a comment belongs to the block.
        String flush = "openapi: \"3.1.0\"\nservers:\n- url: x\n# note\n- url: y\npaths: {}\n";
        assertThat(served(flush, "/a/b")).isEqualTo("openapi: \"3.1.0\"\nservers:\n  - url: \"/a/b\"\npaths: {}\n");
        for (String document : List.of(CORE, last, flow, flush)) {
            assertThat(parse(served(document, "/a/b"))).as(document).isEqualTo(expected(document, "/a/b"));
        }
    }

    @Test
    void onlyAKeyAtTheFirstColumnIsTheKeyServers() {
        String nested = "openapi: \"3.1.0\"\ninfo:\n  servers: keep\nserversExtra: keep\nxservers:\n  - keep\npaths: {}\n";
        // There is no servers key: one is added before paths, and what looked like it is left as it is.
        assertThat(served(nested, "/a/b")).isEqualTo("openapi: \"3.1.0\"\ninfo:\n  servers: keep\nserversExtra: keep\nxservers:\n  - keep\n"
                + "servers:\n  - url: \"/a/b\"\npaths: {}\n");
        assertThat(parse(served(nested, "/a/b"))).isEqualTo(expected(nested, "/a/b"));
    }

    @Test
    void aDocumentWithoutTheKeyGetsOneAndAtTheEndIfThereIsNoPaths() {
        assertThat(served("openapi: \"3.1.0\"\npaths: {}\n", "/a/b")).isEqualTo("openapi: \"3.1.0\"\nservers:\n  - url: \"/a/b\"\npaths: {}\n");
        assertThat(served("openapi: \"3.1.0\"\n", "/a/b")).isEqualTo("openapi: \"3.1.0\"\nservers:\n  - url: \"/a/b\"\n");
        // No line break at the end: one is added, so that the block starts a line.
        assertThat(served("openapi: \"3.1.0\"", "/a/b")).isEqualTo("openapi: \"3.1.0\"\nservers:\n  - url: \"/a/b\"\n");
        assertThat(served("", "/a/b")).isEqualTo("servers:\n  - url: \"/a/b\"\n");
    }

    @Test
    void aDocumentWrittenWithCrLfGetsCrLfInTheBlock() {
        String crlf = CORE.replace("\n", "\r\n");
        String out = served(crlf, "/acme/test");
        assertThat(out).contains("servers:\r\n  - url: \"/acme/test\"\r\npaths:").doesNotContain("variables:");
        assertThat(out.replace("\r\n", "")).doesNotContain("\n");
        assertThat(parse(out)).isEqualTo(expected(crlf, "/acme/test"));
    }

    @Test
    void theUrlIsAQuotedYamlText() {
        String out = served(CORE, "/a\"b\\c");
        assertThat(out).contains("  - url: \"/a\\\"b\\\\c\"\n");
        assertThat(parse(out)).isEqualTo(expected(CORE, "/a\"b\\c"));
    }

    @Test
    void theDigestIsOfTheDocumentAsTheBundleHoldsItAndDiffersWithAnyChange() {
        ServedDocument one = ServedDocument.of(CORE.getBytes(StandardCharsets.UTF_8));
        assertThat(one.digest()).matches("[0-9a-f]{64}").isEqualTo(ServedDocument.of(CORE.getBytes(StandardCharsets.UTF_8)).digest());
        assertThat(ServedDocument.of((CORE + " ").getBytes(StandardCharsets.UTF_8)).digest()).isNotEqualTo(one.digest());
        // Serving does not change what the document is.
        one.withServer("/x/y");
        assertThat(one.digest()).isEqualTo(ServedDocument.of(CORE.getBytes(StandardCharsets.UTF_8)).digest());
    }

    @Test
    void aLargeDocumentIsServedWithOneCopyOfItsBytes() {
        StringBuilder big = new StringBuilder("openapi: \"3.1.0\"\nservers:\n  - url: x\npaths:\n");
        for (int i = 0; i < 40_000; i++) {
            big.append("  \"/p").append(i).append("\":\n    get:\n      summary: \"operation ").append(i).append("\"\n");
        }
        byte[] bytes = big.toString().getBytes(StandardCharsets.UTF_8);
        assertThat(bytes.length).isGreaterThan(2_000_000);
        ServedDocument document = ServedDocument.of(bytes);
        byte[] out = document.withServer("/acme/test");
        assertThat(out.length).isEqualTo(bytes.length - "  - url: x\n".length() + "  - url: \"/acme/test\"\n".length());
        assertThat(new String(out, StandardCharsets.UTF_8)).startsWith("openapi: \"3.1.0\"\nservers:\n  - url: \"/acme/test\"\npaths:\n  \"/p0\":");
    }

    private static final String BLOCK = "servers:\n  - url: \"/u\"\n";

    @Test
    void theKeyIsServersWithItsColonAndNothingElse() {
        assertThat(served("a: 1\nservers:x: 2\npaths:\n", "/u")).isEqualTo("a: 1\nservers:x: 2\n" + BLOCK + "paths:\n");
        assertThat(served("a: 1\nservers:\t\n  - url: old\npaths:\n", "/u")).isEqualTo("a: 1\n" + BLOCK + "paths:\n");
        assertThat(served("a: 1\nservers: []\npaths:\n", "/u")).isEqualTo("a: 1\n" + BLOCK + "paths:\n");
        assertThat(served("a: 1\nservers:", "/u")).isEqualTo("a: 1\n" + BLOCK);
        assertThat(served("a: 1\nserver", "/u")).isEqualTo("a: 1\nserver\n" + BLOCK);
    }

    @Test
    void theBlockEndsAtTheFirstLineThatIsNotPartOfIt() {
        // A sequence may start at the first column, and a comment, a blank line and a break belong to the block.
        assertThat(served("servers:\n- url: old\n# note\n\n- url: older\npaths:\n", "/u")).isEqualTo(BLOCK + "paths:\n");
        assertThat(served("servers:\r\n-\r\n- url: old\r\npaths:\r\n", "/u")).isEqualTo(BLOCK.replace("\n", "\r\n") + "paths:\r\n");
        assertThat(served("servers:\n  - url: old\n-", "/u")).isEqualTo(BLOCK);
        assertThat(served("servers:\n  - url: old\n-\npaths:\n", "/u")).isEqualTo(BLOCK + "paths:\n");
        // A dash that begins a word is a key, and ends the block.
        assertThat(served("servers:\n  - url: old\n-x: 1\n", "/u")).isEqualTo(BLOCK + "-x: 1\n");
        assertThat(served("servers:\n  - url: old\n\tindented: 1\nx: 1\n", "/u")).isEqualTo(BLOCK + "x: 1\n");
    }

    @Test
    void aDocumentWithoutServersGetsTheBlockBeforePathsWhereverPathsIs() {
        assertThat(served("openapi: x\npaths:", "/u")).isEqualTo("openapi: x\n" + BLOCK + "paths:");
        assertThat(served("paths:\n  /a: {}\n", "/u")).isEqualTo(BLOCK + "paths:\n  /a: {}\n");
        assertThat(served("openapi: x", "/u")).isEqualTo("openapi: x\n" + BLOCK);
        assertThat(served("", "/u")).isEqualTo(BLOCK);
        assertThat(served("\nopenapi: x\n", "/u")).isEqualTo("\nopenapi: x\n" + BLOCK);
        assertThat(served("a: 1\npaths:x: 2\npaths:\n", "/u")).isEqualTo("a: 1\npaths:x: 2\n" + BLOCK + "paths:\n");
    }
}
