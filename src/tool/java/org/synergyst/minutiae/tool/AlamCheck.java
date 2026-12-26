package org.synergyst.minutiae.tool;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.annotation.AnnotationCatalog;
import org.synergyst.minutiae.annotation.AnnotationMatrix;
import org.synergyst.minutiae.engine.SafetyConfig;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.Severity;
import org.synergyst.minutiae.lang.plan.Imports;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.verify.VerifyContext;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.rule.RuleId;
import org.synergyst.minutiae.time.DurationSpec;

import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

/**
 * Command-line entry that plans definition units with the compiler of the plugin and prints their diagnostics as JSON.
 *
 * <p>Arguments: the definitions directory, the rule file, the configuration file, and the units to plan as paths relative to the definitions directory. A dash in place of the rule file admits every rule identifier; a dash in place of the configuration file verifies against the built-in annotation catalogue alone. Without units every source at the top of the definitions directory is planned.
 *
 * <p>Each unit is planned by itself through {@link Planner#plan}, with imports read from the definitions directory. The layouts are not assembled, so the checks of a sanction against its layout are not made. The output is one JSON object on standard output, encoded in UTF-8: {@code units} holds, per unit, {@code origin}, {@code read} (whether the source was read), {@code ok} (whether a plan was produced), and {@code diagnostics}, each with {@code severity}, {@code code}, {@code line}, {@code column}, and {@code message}.
 *
 * <p>The entry serves editor tooling; it is not part of the plugin archive and holds no state.
 */
public final class AlamCheck {

    private static final String EXTENSION = ".alam";
    private static final String ABSENT = "-";

    private AlamCheck() {
    }

    /**
     * Plans the named units and prints the report.
     *
     * @param args the definitions directory, the rule file or a dash, the configuration file or a dash, and the units
     * @throws IOException when the definitions directory cannot be listed
     */
    public static void main(final String[] args) throws IOException {
        if (args.length < 3) {
            System.err.println("usage: AlamCheck <definitions-dir> <rules-file|-> <config-file|-> [unit...]");
            System.exit(2);
            return;
        }
        final Path definitions = Path.of(args[0]).toAbsolutePath().normalize();
        final Map<String, Long> rules = readRules(args[1]);
        final VerifyContext context = contextOf(args[2], rules);
        final Predicate<String> ruleExists = rules == null ? id -> true : rules::containsKey;
        final List<String> origins = args.length > 3
                ? Arrays.asList(args).subList(3, args.length) : topLevel(definitions);

        // Imports resolve relative to the definitions directory and are confined to it, as in the loading service.
        final Imports.Loader loader = path -> {
            final Path target = definitions.resolve(path).normalize();
            if (!target.startsWith(definitions) || !Files.isRegularFile(target)) {
                return null;
            }
            try {
                return Files.readString(target);
            } catch (final IOException e) {
                return null;
            }
        };

        final StringBuilder out = new StringBuilder(1024).append("{\"units\":[");
        boolean first = true;
        for (final String origin : origins) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append("{\"origin\":");
            quote(out, origin);
            final Path target = definitions.resolve(origin).normalize();
            String text = null;
            if (target.startsWith(definitions) && Files.isRegularFile(target)) {
                try {
                    text = Files.readString(target);
                } catch (final IOException e) {
                    // Reported as a unit that was not read.
                }
            }
            if (text == null) {
                out.append(",\"read\":false,\"ok\":false,\"diagnostics\":[]}");
                continue;
            }
            final Planner.Result result = Planner.plan(origin, text, ruleExists, loader, context);
            out.append(",\"read\":true,\"ok\":").append(result.ok()).append(",\"diagnostics\":[");
            boolean firstDiagnostic = true;
            for (final Diagnostic d : result.diagnostics()) {
                if (!firstDiagnostic) {
                    out.append(',');
                }
                firstDiagnostic = false;
                out.append("{\"severity\":\"").append(d.severity() == Severity.ERROR ? "error" : "warning")
                        .append("\",\"code\":");
                quote(out, d.code());
                out.append(",\"line\":").append(d.line()).append(",\"column\":").append(d.column()).append(",\"message\":");
                quote(out, d.message());
                out.append('}');
            }
            out.append("]}");
        }
        out.append("]}");

        // The platform encoding of standard output is not UTF-8 everywhere; the report is.
        final PrintStream utf8 = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        utf8.println(out);
        utf8.flush();
    }

    /** Lists the sources at the top of the definitions directory in file-name order, the order the loading service plans them in. */
    private static List<String> topLevel(final Path definitions) throws IOException {
        final List<String> names = new ArrayList<>();
        try (final Stream<Path> entries = Files.list(definitions)) {
            entries.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(EXTENSION))
                    .sorted()
                    .forEach(names::add);
        }
        return names;
    }

    /**
     * Reads the rule identifiers of a rule file with the limitation period of each, zero for none. An entry the registry would reject is left out.
     *
     * @return the rules, or null when no rule file is given or it cannot be read, upon which every identifier is admitted
     */
    private static Map<String, Long> readRules(final String file) {
        if (file.equals(ABSENT)) {
            return null;
        }
        final YamlConfiguration yaml = new YamlConfiguration();
        // Rule identifiers contain dots; a separator outside their grammar keeps them whole.
        yaml.options().pathSeparator('\u0000');
        try {
            yaml.load(new File(file));
        } catch (final IOException | InvalidConfigurationException e) {
            return null;
        }
        final ConfigurationSection section = yaml.getConfigurationSection("rules");
        if (section == null) {
            return null;
        }
        final Map<String, Long> out = new HashMap<>();
        for (final String id : section.getKeys(false)) {
            if (RuleId.validate(id) != null) {
                continue;
            }
            final ConfigurationSection entry = section.getConfigurationSection(id);
            final String description = (entry != null ? entry.getString("text", "") : section.getString(id, "")).trim();
            if (description.isEmpty()) {
                continue;
            }
            long limit = 0L;
            if (entry != null && entry.contains("limitation")) {
                try {
                    final DurationSpec spec = DurationSpec.parse(String.valueOf(entry.get("limitation")).trim());
                    if (spec.permanent() || spec.millis() <= 0L) {
                        continue;
                    }
                    limit = spec.millis();
                } catch (final IllegalArgumentException e) {
                    continue;
                }
            }
            out.put(id, limit);
        }
        return out;
    }

    /** Builds the enforcement facts from a configuration file: the annotation matrix and the grants of the system actor, beside the limitation periods of the rules. */
    private static VerifyContext contextOf(final String file, final Map<String, Long> rules) {
        final AnnotationCatalog catalog = AnnotationCatalog.builtIn();
        final ToLongFunction<String> limitation = rules == null ? null : id -> {
            final Long ms = rules.get(id);
            return ms == null ? 0L : ms;
        };
        if (file.equals(ABSENT)) {
            return new VerifyContext(catalog, null, null, limitation);
        }
        final YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(new File(file));
        } catch (final IOException | InvalidConfigurationException e) {
            return new VerifyContext(catalog, null, null, limitation);
        }
        final KernelLogger log = new KernelLogger(LoggerFactory.getLogger("alam-check"), System.nanoTime(), false);
        final AnnotationMatrix matrix = AnnotationMatrix.build(catalog, yaml.getConfigurationSection("annotations"), log);
        final Predicate<String> grants = SafetyConfig.from(yaml.getConfigurationSection("alam")).systemActor().predicate();
        return new VerifyContext(catalog, matrix, grants, limitation);
    }

    /** Appends a text as a JSON string. */
    private static void quote(final StringBuilder out, final String text) {
        out.append('"');
        for (int i = 0, n = text.length(); i < n; i++) {
            final char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }
}