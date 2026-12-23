package ai.generativearchitects.slay400.gateway.metrics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A small, strict reader of the Prometheus text exposition format 0.0.4, for the tests (kickoff 08, Part C): every line is a
 * {@code # HELP}, a {@code # TYPE} or a sample; every sample belongs to a metric of {@link Metrics#CATALOGUE} whose {@code # TYPE}
 * came first, with exactly its labels (and {@code le} for a bucket); label values are quoted and escaped; values are numbers;
 * the buckets of a histogram are cumulative and {@code +Inf} equals {@code _count}. Anything else throws.
 */
public final class PrometheusText {

    /** One sample: its name, its labels in the order written, and its value. */
    public record Sample(String name, Map<String, String> labels, double value) {
    }

    private static final Pattern NAME = Pattern.compile("[a-zA-Z_:][a-zA-Z0-9_:]*");

    private final List<Sample> samples;

    private PrometheusText(List<Sample> samples) {
        this.samples = List.copyOf(samples);
    }

    /** Reads the text; throws {@link IllegalArgumentException} with the line at the first thing that is not right. */
    public static PrometheusText parse(String text) {
        Map<String, Metrics.Metric> catalogue = new LinkedHashMap<>();
        Metrics.CATALOGUE.forEach(metric -> catalogue.put(metric.name(), metric));
        Map<String, String> types = new LinkedHashMap<>();
        List<Sample> samples = new ArrayList<>();
        if (!text.endsWith("\n")) {
            throw new IllegalArgumentException("the text does not end with a line feed");
        }
        for (String line : text.substring(0, text.length() - 1).split("\n", -1)) {
            if (line.startsWith("# HELP ")) {
                String name = line.substring(7).split(" ", 2)[0];
                if (!catalogue.containsKey(name)) {
                    throw new IllegalArgumentException("HELP of a metric not in the catalogue: " + line);
                }
                continue;
            }
            if (line.startsWith("# TYPE ")) {
                String[] parts = line.substring(7).split(" ");
                if (parts.length != 2 || !catalogue.containsKey(parts[0]) || !catalogue.get(parts[0]).type().word().equals(parts[1])) {
                    throw new IllegalArgumentException("TYPE that is not the catalogue's: " + line);
                }
                if (types.put(parts[0], parts[1]) != null) {
                    throw new IllegalArgumentException("a second TYPE: " + line);
                }
                continue;
            }
            samples.add(sample(line, catalogue, types));
        }
        PrometheusText read = new PrometheusText(samples);
        read.checkHistograms();
        return read;
    }

    private static Sample sample(String line, Map<String, Metrics.Metric> catalogue, Map<String, String> types) {
        Matcher name = NAME.matcher(line);
        if (!name.lookingAt()) {
            throw new IllegalArgumentException("not a sample: " + line);
        }
        String sampleName = name.group();
        int at = name.end();
        Map<String, String> labels = new LinkedHashMap<>();
        if (at < line.length() && line.charAt(at) == '{') {
            at++;
            while (line.charAt(at) != '}') {
                Matcher label = NAME.matcher(line).region(at, line.length());
                if (!label.lookingAt() || line.charAt(label.end()) != '=' || line.charAt(label.end() + 1) != '"') {
                    throw new IllegalArgumentException("a label that is not name=\"value\": " + line);
                }
                at = label.end() + 2;
                StringBuilder value = new StringBuilder();
                while (line.charAt(at) != '"') {
                    char c = line.charAt(at++);
                    if (c == '\\') {
                        char e = line.charAt(at++);
                        value.append(switch (e) {
                            case '\\' -> '\\';
                            case '"' -> '"';
                            case 'n' -> '\n';
                            default -> throw new IllegalArgumentException("an escape that is not \\\\, \\\" or \\n: " + line);
                        });
                    } else {
                        value.append(c);
                    }
                }
                at++;
                if (labels.put(label.group(), value.toString()) != null) {
                    throw new IllegalArgumentException("a label twice: " + line);
                }
                if (line.charAt(at) == ',') {
                    at++;
                }
            }
            at++;
        }
        if (at >= line.length() || line.charAt(at) != ' ') {
            throw new IllegalArgumentException("no value: " + line);
        }
        double value;
        try {
            value = Double.parseDouble(line.substring(at + 1));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("a value that is not a number: " + line);
        }
        String metric = metricOf(sampleName, catalogue);
        if (!types.containsKey(metric)) {
            throw new IllegalArgumentException("a sample before its TYPE: " + line);
        }
        List<String> expected = new ArrayList<>(catalogue.get(metric).labels());
        if (sampleName.endsWith("_bucket")) {
            expected.add("le");
        }
        if (!new ArrayList<>(labels.keySet()).equals(expected)) {
            throw new IllegalArgumentException("labels " + labels.keySet() + " instead of " + expected + ": " + line);
        }
        return new Sample(sampleName, labels, value);
    }

    private static String metricOf(String sampleName, Map<String, Metrics.Metric> catalogue) {
        if (catalogue.containsKey(sampleName)) {
            return sampleName;
        }
        for (String suffix : Set.of("_bucket", "_sum", "_count")) {
            if (sampleName.endsWith(suffix)) {
                String base = sampleName.substring(0, sampleName.length() - suffix.length());
                Metrics.Metric found = catalogue.get(base);
                if (found != null && (found.type() == Metrics.Type.HISTOGRAM || found.type() == Metrics.Type.SUMMARY && !suffix.equals("_bucket"))) {
                    return base;
                }
            }
        }
        throw new IllegalArgumentException("a sample of no metric of the catalogue: " + sampleName);
    }

    /** Every series of a histogram: buckets in the order of its bounds ({@link Metrics#bucketsOf}) then +Inf, cumulative, +Inf equal to _count. */
    private void checkHistograms() {
        Map<String, List<Sample>> buckets = new TreeMap<>();
        Map<String, Double> counts = new TreeMap<>();
        Map<String, String> names = new TreeMap<>();
        for (Sample sample : samples) {
            if (sample.name().endsWith("_bucket")) {
                Map<String, String> without = new LinkedHashMap<>(sample.labels());
                without.remove("le");
                buckets.computeIfAbsent(sample.name().replace("_bucket", "") + without, key -> new ArrayList<>()).add(sample);
                names.put(sample.name().replace("_bucket", "") + without, sample.name().replace("_bucket", ""));
            } else if (sample.name().endsWith("_count")) {
                counts.put(sample.name().replace("_count", "") + sample.labels(), sample.value());
            }
        }
        buckets.forEach((series, list) -> {
            double[] bounds = Metrics.bucketsOf(names.get(series));
            for (int i = 0; i < bounds.length; i++) {
                if (!list.get(i).labels().get("le").equals(Metrics.number(bounds[i]))) {
                    throw new IllegalArgumentException("the buckets of " + series + " are not those of the catalogue");
                }
            }
            if (list.size() != bounds.length + 1 || !list.get(list.size() - 1).labels().get("le").equals("+Inf")) {
                throw new IllegalArgumentException("the buckets of " + series + " are not those of the catalogue");
            }
            for (int i = 1; i < list.size(); i++) {
                if (list.get(i).value() < list.get(i - 1).value()) {
                    throw new IllegalArgumentException("the buckets of " + series + " are not cumulative");
                }
            }
            if (!Objects.equals(counts.get(series), list.get(list.size() - 1).value())) {
                throw new IllegalArgumentException("+Inf of " + series + " is not its _count");
            }
        });
    }

    /** Every sample, in the order written. */
    public List<Sample> samples() {
        return samples;
    }

    /** The samples of this name. */
    public List<Sample> named(String name) {
        return samples.stream().filter(sample -> sample.name().equals(name)).toList();
    }

    /** The value of the one sample of this name whose labels include these pairs, or {@code null} when there is none. */
    public Double value(String name, String... labelPairs) {
        Double found = null;
        for (Sample sample : named(name)) {
            boolean all = true;
            for (int i = 0; i < labelPairs.length; i += 2) {
                all &= labelPairs[i + 1].equals(sample.labels().get(labelPairs[i]));
            }
            if (all) {
                if (found != null) {
                    throw new IllegalArgumentException("more than one sample of " + name + " with these labels");
                }
                found = sample.value();
            }
        }
        return found;
    }
}
