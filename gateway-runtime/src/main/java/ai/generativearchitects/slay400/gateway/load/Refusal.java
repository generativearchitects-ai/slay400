package ai.generativearchitects.slay400.gateway.load;

import ai.generativearchitects.slay400.gateway.log.JsonLogFormatter;
import ai.generativearchitects.slay400.gateway.log.LogFields;
import ai.generativearchitects.slay400.gateway.log.LogRedaction;
import ai.generativearchitects.slay400.pcml.diagnostics.Diagnostic;
import ai.generativearchitects.slay400.report.Report;
import ai.generativearchitects.slay400.report.TextReport;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The warning of a reload that was refused, of the bundles or of the certificate (kickoff 15, Part B): the number of problems,
 * in all and by code, as fields, and in the message whole diagnostics only, as many as fit the bound of a message, then one
 * sentence with how many are not shown and the command that shows them all. A record that holds every diagnostic reads as the
 * report does, with its count.
 */
final class Refusal {

    private Refusal() {
    }

    /** What to log: the message and the fields. */
    record Logged(String message, LogFields fields) {
    }

    /**
     * @param intro  what happened, one sentence
     * @param report the diagnostics that refused it
     * @param config the configuration file, for the command that shows all of them
     */
    static Logged of(String intro, Report report, Path config) {
        Map<String, Integer> byCode = new TreeMap<>();
        report.diagnostics().forEach(d -> byCode.merge(d.code(), 1, Integer::sum));
        LogFields fields = LogFields.none().problems(byCode);
        if (byCode.size() == 1) {
            fields = fields.code(byCode.keySet().iterator().next());
        }
        String whole = intro + "\n" + TextReport.render(report);
        if (fits(whole)) {
            return new Logged(whole, fields);
        }
        List<Diagnostic> sorted = report.sorted();
        StringBuilder shown = new StringBuilder(intro).append('\n');
        String message = shown + closing(sorted.size(), config);
        for (int i = 0; i < sorted.size(); i++) {
            shown.append(TextReport.line(report, sorted.get(i))).append('\n');
            String candidate = shown + closing(sorted.size() - i - 1, config);
            if (!fits(candidate)) {
                break;
            }
            message = candidate;
        }
        return new Logged(message, fields);
    }

    /** Whether the formatter writes the whole of it: it redacts a message first, and cuts it after that. */
    private static boolean fits(String message) {
        return LogRedaction.apply(message).length() <= JsonLogFormatter.MAX_MESSAGE;
    }

    private static String closing(int hidden, Path config) {
        String file = config.toAbsolutePath().toString();
        String command = "slay400-gateway check --config " + (file.chars().anyMatch(Character::isWhitespace) ? "\"" + file + "\"" : file);
        if (hidden == 0) {
            return ""; // every diagnostic is there; only the count line did not fit, and the fields give the count
        }
        String what = hidden == 1 ? "1 more problem is not shown" : hidden + " more problems are not shown";
        return what + "; " + command + " shows all of them.";
    }
}
