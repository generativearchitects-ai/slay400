package ai.generativearchitects.slay400.gateway.pipeline;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * The OpenAPI document of one API as its bundle holds it, ready to be served with the one change that serving makes: its
 * {@code servers} names the address it is served at (kickoff 16). The core writes {@code servers} with two variables, tenant and
 * environment, which mean nothing to a tool that reads the document from a gateway.
 *
 * <p><b>How the change is made.</b> The document is not parsed and written again. At load, one pass over its bytes finds the
 * top-level key {@code servers} (a line that begins with it at the first column) and where its block ends (the next line that
 * begins at the first column with anything but a space, a tab, {@code -} or {@code #}); what is before and what is after are kept,
 * and serving writes the first, a new block of one server, and the second. The cost is one copy of the document for each request,
 * and nothing else; a parse and a write of a large document is not paid for. A document without the key gets one, before
 * {@code paths}.
 */
public final class ServedDocument {

    private final byte[] before;
    private final byte[] after;
    private final String newline;
    private final String digest;

    private ServedDocument(byte[] before, byte[] after, String newline, String digest) {
        this.before = before;
        this.after = after;
        this.newline = newline;
        this.digest = digest;
    }

    /**
     * The document, split around its {@code servers} block.
     *
     * @throws NullPointerException if {@code document} is {@code null}
     */
    public static ServedDocument of(byte[] document) {
        Objects.requireNonNull(document, "document");
        int firstBreak = indexOf(document, (byte) '\n', 0);
        String newline = firstBreak > 0 && document[firstBreak - 1] == '\r' ? "\r\n" : "\n";
        int start = -1;
        int end = -1;
        int pathsAt = -1;
        int line = 0;
        while (line < document.length) {
            int next = nextLine(document, line);
            if (start < 0 && startsWith(document, line, "servers:") && keyEnds(document, line + "servers:".length())) {
                start = line;
            } else if (start >= 0 && end < 0 && line > start && endsBlock(document, line)) {
                end = line;
            }
            if (pathsAt < 0 && startsWith(document, line, "paths:") && keyEnds(document, line + "paths:".length())) {
                pathsAt = line;
            }
            line = next;
        }
        if (start >= 0) {
            return new ServedDocument(slice(document, 0, start), slice(document, end < 0 ? document.length : end, document.length), newline, digest(document));
        }
        int at = pathsAt >= 0 ? pathsAt : document.length;
        byte[] head = slice(document, 0, at);
        // A document that does not end in a line break gets one, so that the block starts a line.
        if (head.length > 0 && head[head.length - 1] != '\n') {
            head = concat(head, newline.getBytes(StandardCharsets.US_ASCII));
        }
        return new ServedDocument(head, slice(document, at, document.length), newline, digest(document));
    }

    /** The SHA-256 of the document as the bundle holds it, in hexadecimal. */
    public String digest() {
        return digest;
    }

    /**
     * The document with one server, the address given as a relative URL.
     *
     * @param url for example {@code /acme/test}; written as a double-quoted YAML text
     */
    public byte[] withServer(String url) {
        byte[] block = ("servers:" + newline + "  - url: " + quote(url) + newline).getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[before.length + block.length + after.length];
        System.arraycopy(before, 0, out, 0, before.length);
        System.arraycopy(block, 0, out, before.length, block.length);
        System.arraycopy(after, 0, out, before.length + block.length, after.length);
        return out;
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20 || c == 0x7f) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }

    // ------------------------------------------------------------------ bytes

    private static int nextLine(byte[] bytes, int from) {
        int i = indexOf(bytes, (byte) '\n', from);
        return i < 0 ? bytes.length : i + 1;
    }

    private static int indexOf(byte[] bytes, byte value, int from) {
        for (int i = from; i < bytes.length; i++) {
            if (bytes[i] == value) {
                return i;
            }
        }
        return -1;
    }

    private static boolean startsWith(byte[] bytes, int at, String text) {
        if (at + text.length() > bytes.length) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (bytes[at + i] != text.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** After the key, a space, a line break or the end: {@code servers:} and not {@code servers:x}. */
    private static boolean keyEnds(byte[] bytes, int at) {
        return at >= bytes.length || bytes[at] == ' ' || bytes[at] == '\t' || bytes[at] == '\r' || bytes[at] == '\n';
    }

    /** Whether a line, which follows the key, is the first one after its block: it begins at the first column with something else. */
    private static boolean endsBlock(byte[] bytes, int line) {
        byte first = bytes[line];
        if (first == ' ' || first == '\t' || first == '\r' || first == '\n' || first == '#') {
            return false;
        }
        return !(first == '-' && (line + 1 >= bytes.length || bytes[line + 1] == ' ' || bytes[line + 1] == '\r' || bytes[line + 1] == '\n'));
    }

    private static byte[] slice(byte[] bytes, int from, int to) {
        byte[] out = new byte[to - from];
        System.arraycopy(bytes, from, out, 0, out.length);
        return out;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] out = new byte[a.length + b.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        return out;
    }

    private static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
