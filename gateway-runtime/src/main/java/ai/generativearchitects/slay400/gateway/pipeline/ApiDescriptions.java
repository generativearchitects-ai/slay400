package ai.generativearchitects.slay400.gateway.pipeline;

import java.io.ByteArrayOutputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * What the gateway says about its own APIs at {@code /{tenant}/{environment}/openapi} (kickoff 16, decision 175): the address
 * parsing, the listing as JSON for a program and as plain HTML for a person, which one a request asks for, the document of an API
 * with its {@code servers}, and the {@code ETag}. Everything here is a function of the snapshot's {@link TenantDescriptions}, the
 * tenant, the environment and the request: nothing is read from a bundle or a backend.
 *
 * <p>Both forms of the listing are written from one {@link Listing}, so they cannot say different things.
 */
public final class ApiDescriptions {

    /** The media type of a document. */
    public static final String DOCUMENT_TYPE = "application/yaml";
    /** The media type of the listing for a program. */
    public static final String JSON_TYPE = "application/json";
    /** The media type of the listing for a person. */
    public static final String HTML_TYPE = "text/html; charset=utf-8";
    /** The methods these addresses answer. */
    public static final String ALLOW = "GET, HEAD";

    /** Which listing a request asks for. */
    public enum Form {
        JSON, HTML
    }

    /** What an address below {@code /openapi} is. */
    public sealed interface Target permits ListingTarget, DocumentTarget, UnknownTarget {
    }

    /** {@code /openapi}. */
    public record ListingTarget() implements Target {
    }

    /** {@code /openapi/{bundle}/{api}.yaml} of an API the snapshot has. */
    public record DocumentTarget(ApiDescription api) implements Target {
    }

    /** Any other address below {@code /openapi}: it is answered 404 whatever the method. */
    public record UnknownTarget() implements Target {
    }

    /** The listing, as data: what the JSON and the HTML both say. */
    public record Listing(String tenant, String environment, List<Api> apis) {

        /** One API: its bundle, its names, the address of its document, and its operations with full paths. */
        public record Api(String bundle, String bundleVersion, String name, String title, Optional<String> document, List<Op> operations) {
        }

        /** One operation: the method, the full path with tenant and environment, and the summary if there is one. */
        public record Op(String method, String path, Optional<String> summary) {
        }
    }

    private ApiDescriptions() {
    }

    // ------------------------------------------------------------------ addresses

    /**
     * What an address that begins with {@code /openapi} is.
     *
     * @param rest         the address after the tenant and the environment, for example {@code /openapi/shop/orders.yaml}
     * @param descriptions the APIs of the tenant
     */
    public static Target target(String rest, TenantDescriptions descriptions) {
        String[] segments = rest.substring(1).split("/", -1);
        if (segments.length == 1) {
            return new ListingTarget();
        }
        if (segments.length != 3 || !segments[2].endsWith(".yaml")) {
            return new UnknownTarget();
        }
        Optional<String> bundle = decode(segments[1]);
        Optional<String> api = decode(segments[2].substring(0, segments[2].length() - ".yaml".length()));
        if (bundle.isEmpty() || api.isEmpty()) {
            return new UnknownTarget();
        }
        return descriptions.find(bundle.get(), api.get()).filter(found -> found.document().isPresent())
                .<Target>map(DocumentTarget::new).orElseGet(UnknownTarget::new);
    }

    /** The text of a path segment with its percent escapes decoded once, as the route table does; empty if it is not valid UTF-8. */
    static Optional<String> decode(String segment) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(segment.length());
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c == '%') {
                if (i + 2 >= segment.length()) {
                    return Optional.empty();
                }
                int high = Character.digit(segment.charAt(i + 1), 16);
                int low = Character.digit(segment.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    return Optional.empty();
                }
                bytes.write(high * 16 + low);
                i += 2;
            } else {
                byte[] encoded = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                if (Character.isHighSurrogate(c) && i + 1 < segment.length()) {
                    encoded = segment.substring(i, i + 2).getBytes(StandardCharsets.UTF_8);
                    i++;
                }
                bytes.write(encoded, 0, encoded.length);
            }
        }
        try {
            return Optional.of(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes.toByteArray())).toString());
        } catch (CharacterCodingException e) {
            return Optional.empty();
        }
    }

    private static String encode(String text) {
        StringBuilder out = new StringBuilder();
        for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xff);
            if (c < 0x80 && (Character.isLetterOrDigit(c) || c == '-' || c == '.' || c == '_' || c == '~')) {
                out.append(c);
            } else {
                out.append('%').append(String.format("%02X", b & 0xff));
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ which form

    /**
     * The form a request asks for: HTML only when its {@code Accept} prefers {@code text/html} to {@code application/json} (a
     * higher quality); otherwise JSON, which is also what no preference and a preference for neither get.
     *
     * @param accept the values of the {@code Accept} headers, if any
     */
    public static Form negotiate(List<String> accept) {
        double html = -1;
        double json = -1;
        int htmlSpecific = 0;
        int jsonSpecific = 0;
        for (String value : accept) {
            for (String range : value.split(",")) {
                String[] parts = range.split(";");
                String type = parts[0].strip().toLowerCase(Locale.ROOT);
                double quality = 1;
                for (int i = 1; i < parts.length; i++) {
                    String parameter = parts[i].strip().toLowerCase(Locale.ROOT);
                    if (parameter.startsWith("q=")) {
                        try {
                            quality = Math.max(0, Math.min(1, Double.parseDouble(parameter.substring(2).strip())));
                        } catch (NumberFormatException e) {
                            quality = 0;
                        }
                    }
                }
                int htmlRank = rank(type, "text/html", "text/*");
                if (htmlRank > 0 && htmlRank > htmlSpecific) {
                    htmlSpecific = htmlRank;
                    html = quality;
                }
                int jsonRank = rank(type, "application/json", "application/*");
                if (jsonRank > 0 && jsonRank > jsonSpecific) {
                    jsonSpecific = jsonRank;
                    json = quality;
                }
            }
        }
        return html > 0 && html > json ? Form.HTML : Form.JSON;
    }

    /** How specifically a range names a type: 3 for the type itself, 2 for its family, 1 for anything, 0 for neither. */
    private static int rank(String range, String type, String family) {
        if (range.equals(type)) {
            return 3;
        }
        if (range.equals(family)) {
            return 2;
        }
        return range.equals("*/*") ? 1 : 0;
    }

    // ------------------------------------------------------------------ the listing

    /** The listing of a tenant's APIs in an environment, with the full paths. */
    public static Listing listing(String tenant, String environment, TenantDescriptions descriptions) {
        List<Listing.Api> apis = new ArrayList<>();
        for (ApiDescription api : descriptions.apis()) {
            List<Listing.Op> operations = new ArrayList<>();
            for (ApiDescription.Operation operation : api.operations()) {
                operations.add(new Listing.Op(operation.method(), "/" + tenant + "/" + environment + operation.route(), operation.summary()));
            }
            Optional<String> document = api.document().map(d -> documentAddress(tenant, environment, api));
            apis.add(new Listing.Api(api.bundle(), api.bundleVersion(), api.name(), api.title(), document, operations));
        }
        return new Listing(tenant, environment, apis);
    }

    /** The address of the document of an API. */
    public static String documentAddress(String tenant, String environment, ApiDescription api) {
        return "/" + tenant + "/" + environment + "/openapi/" + encode(api.bundle()) + "/" + encode(api.name()) + ".yaml";
    }

    /** The listing as one JSON object, indented, ending in a line break. */
    public static byte[] json(Listing listing) {
        StringBuilder out = new StringBuilder("{\n");
        out.append("  \"tenant\": ").append(AccessRecord.quote(listing.tenant())).append(",\n");
        out.append("  \"environment\": ").append(AccessRecord.quote(listing.environment())).append(",\n");
        out.append("  \"apis\": [");
        for (int i = 0; i < listing.apis().size(); i++) {
            Listing.Api api = listing.apis().get(i);
            out.append(i == 0 ? "\n" : ",\n").append("    {\n");
            out.append("      \"bundle\": ").append(AccessRecord.quote(api.bundle())).append(",\n");
            out.append("      \"bundleVersion\": ").append(AccessRecord.quote(api.bundleVersion())).append(",\n");
            out.append("      \"name\": ").append(AccessRecord.quote(api.name())).append(",\n");
            out.append("      \"title\": ").append(AccessRecord.quote(api.title())).append(",\n");
            api.document().ifPresent(d -> out.append("      \"document\": ").append(AccessRecord.quote(d)).append(",\n"));
            out.append("      \"operations\": [");
            for (int j = 0; j < api.operations().size(); j++) {
                Listing.Op operation = api.operations().get(j);
                out.append(j == 0 ? "\n" : ",\n").append("        {\"method\": ").append(AccessRecord.quote(operation.method()))
                        .append(", \"path\": ").append(AccessRecord.quote(operation.path()));
                operation.summary().ifPresent(s -> out.append(", \"summary\": ").append(AccessRecord.quote(s)));
                out.append('}');
            }
            out.append(api.operations().isEmpty() ? "]\n" : "\n      ]\n").append("    }");
        }
        out.append(listing.apis().isEmpty() ? "]\n" : "\n  ]\n").append("}\n");
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The listing as one plain HTML page: no script, no style sheet, no image, no link to anywhere but the documents, nothing to
     * fetch. Every text that comes from a bundle is escaped.
     */
    public static byte[] html(Listing listing) {
        String title = "APIs of " + listing.tenant() + " / " + listing.environment();
        StringBuilder out = new StringBuilder("<!doctype html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        out.append("<title>").append(escape(title)).append("</title>\n</head>\n<body>\n");
        out.append("<h1>").append(escape(title)).append("</h1>\n");
        if (listing.apis().isEmpty()) {
            out.append("<p>No API is served here.</p>\n");
        }
        for (Listing.Api api : listing.apis()) {
            out.append("<h2>").append(escape(api.title())).append("</h2>\n");
            out.append("<p>API ").append(escape(api.name())).append(", bundle ").append(escape(api.bundle())).append(' ')
                    .append(escape(api.bundleVersion())).append('.');
            api.document().ifPresent(d -> out.append(" <a href=\"").append(escape(d)).append("\">OpenAPI document</a>"));
            out.append("</p>\n<ul>\n");
            for (Listing.Op operation : api.operations()) {
                out.append("<li><code>").append(escape(operation.method())).append(' ').append(escape(operation.path())).append("</code>");
                operation.summary().ifPresent(s -> out.append(' ').append(escape(s)));
                out.append("</li>\n");
            }
            out.append("</ul>\n");
        }
        return out.append("</body>\n</html>\n").toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Text safe in HTML content and in a quoted attribute. */
    static String escape(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------------------ the document, the ETag

    /** The document of an API with {@code servers} set to {@code /{tenant}/{environment}}. */
    public static byte[] document(String tenant, String environment, ApiDescription api) {
        return api.document().orElseThrow().withServer("/" + tenant + "/" + environment);
    }

    /**
     * An {@code ETag}: it changes when the snapshot does, and differs between tenants, environments and what is asked for, since
     * what is served differs.
     *
     * @param what {@code json}, {@code html}, or {@code document:<bundle>/<api>}
     */
    public static String etag(TenantDescriptions descriptions, String tenant, String environment, String what) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : new String[] {descriptions.digest(), tenant, environment, what}) {
                digest.update(part.getBytes(StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return "\"" + HexFormat.of().formatHex(digest.digest()).substring(0, 32) + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Whether a conditional request is satisfied: {@code If-None-Match} is {@code *}, or lists the {@code ETag}, weak or strong.
     *
     * @param ifNoneMatch the values of the header, if any
     */
    public static boolean notModified(List<String> ifNoneMatch, String etag) {
        for (String value : ifNoneMatch) {
            for (String candidate : value.split(",")) {
                String tag = candidate.strip();
                if (tag.equals("*") || (tag.startsWith("W/") ? tag.substring(2) : tag).equals(etag)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The values of a header, by name in any letter case; empty if there is none. */
    public static List<String> header(Map<String, List<String>> headers, String name) {
        List<String> values = new ArrayList<>();
        headers.forEach((key, list) -> {
            if (key.equalsIgnoreCase(name)) {
                values.addAll(list);
            }
        });
        return values;
    }
}
