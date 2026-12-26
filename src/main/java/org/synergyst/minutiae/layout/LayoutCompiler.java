package org.synergyst.minutiae.layout;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.synergyst.minutiae.annotation.AnnotationRegistry;
import org.synergyst.minutiae.annotation.AnnotationTokenParser;
import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.rule.RuleRegistry;
import org.synergyst.minutiae.time.DurationSpec;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Compiles layout definitions into the set of invocable layouts.
 *
 * <p>The result is a function of two inputs: the definitions of the layout file and the definitions stamped by definition units. Both of its callers go through this class, so they cannot disagree: the layout registry publishes the result, and the unit loader computes it ahead of the registry to verify the sanctions that units issue under a layout.
 *
 * <p>Compilation proceeds in phases. A file definition whose scalar or annotation fields are malformed is skipped and does not abort the read. Stamped definitions are merged in; one whose key is already taken is discarded, the earlier definition prevailing, so the file is authoritative over every unit. The combined definitions are flattened through {@link LayoutResolver}, which isolates inheritance failures. Each resolved layout is then validated:
 * <ul>
 *   <li>A declared rule that is absent from the rule registry disables the layout.</li>
 *   <li>An invocable (non-private) layout without a rule, without a measure, or with a measure/duration temporal mismatch, is disabled.</li>
 * </ul>
 * Private layouts are consumed as inheritance bases and are not invocable.
 *
 * <p>The compiler logs nothing. Everything worth reporting is returned as notes, so a caller that compiles speculatively stays silent and the registry reports once. The compiler holds no mutable state and is safe for concurrent use; {@link #read} performs file I/O and must not run on the server main thread outside boot and reload.
 */
public final class LayoutCompiler {

    /**
     * Provisions the default layout file from the plugin jar when absent.
     */
    @FunctionalInterface
    public interface ResourceSaver {
        void saveIfAbsent(String resourceName);
    }

    /** Weight of a note. */
    public enum Level {
        TRACE, WARN, ERROR
    }

    /**
     * One reportable finding of a read or a compilation.
     *
     * @param level   weight of the finding
     * @param message description
     */
    public record Note(Level level, String message) {
    }

    /**
     * One read of the layout file.
     *
     * @param definitions the well-formed file definitions by key
     * @param notes       findings of the read
     */
    public record Source(Map<String, LayoutDefinition> definitions, List<Note> notes) {

        public Source {
            definitions = Map.copyOf(definitions);
            notes = List.copyOf(notes);
        }
    }

    /**
     * The outcome of one compilation.
     *
     * @param invocable    the invocable layouts by key
     * @param privateCount number of private layouts resolved
     * @param disabled     number of layouts dropped by resolution or validation
     * @param notes        findings of the read and the compilation, in order
     */
    public record Compiled(Map<String, Layout> invocable, int privateCount, int disabled, List<Note> notes) {

        public Compiled {
            invocable = Map.copyOf(invocable);
            notes = List.copyOf(notes);
        }
    }

    private final RuleRegistry rules;
    private final AnnotationRegistry annotations;
    private final File dataFolder;
    private final String fileName;
    private final ResourceSaver resourceSaver;

    /**
     * Creates the compiler.
     *
     * @param rules         rule registry layouts are validated against
     * @param annotations   annotation model layout annotations are validated against
     * @param dataFolder    the plugin data folder
     * @param fileName      layout file name inside the data folder
     * @param resourceSaver provisions the default layout file when absent
     */
    public LayoutCompiler(final RuleRegistry rules, final AnnotationRegistry annotations, final File dataFolder,
                          final String fileName, final ResourceSaver resourceSaver) {
        this.rules = Objects.requireNonNull(rules, "rules");
        this.annotations = Objects.requireNonNull(annotations, "annotations");
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.fileName = Objects.requireNonNull(fileName, "fileName");
        this.resourceSaver = Objects.requireNonNull(resourceSaver, "resourceSaver");
    }

    /**
     * Reads the layout file once.
     *
     * @return the file definitions and the findings of the read
     */
    public Source read() {
        final List<Note> notes = new ArrayList<>(4);
        final File file = new File(dataFolder, fileName);
        if (!file.exists()) {
            notes.add(new Note(Level.TRACE, "layout file absent; provisioning default '" + fileName + "'"));
            resourceSaver.saveIfAbsent(fileName);
        }
        // The file is loaded explicitly so a parse failure is reported instead of degrading silently to a partial configuration.
        final YamlConfiguration yaml = new YamlConfiguration();
        if (file.exists()) {
            try {
                yaml.load(file);
            } catch (final IOException e) {
                notes.add(new Note(Level.ERROR, "failed to read layout file '" + file.getName() + "': " + e.getMessage()));
            } catch (final InvalidConfigurationException e) {
                notes.add(new Note(Level.ERROR, "layout file '" + file.getName() + "' is not valid YAML: " + e.getMessage()));
            }
        }
        final Map<String, LayoutDefinition> definitions = new HashMap<>();
        final ConfigurationSection root = yaml.getConfigurationSection("layouts");
        if (root == null) {
            notes.add(new Note(Level.TRACE, "no 'layouts' section present; relying on stamped definitions"));
            return new Source(definitions, notes);
        }
        for (final String key : root.getKeys(false)) {
            final ConfigurationSection ls = root.getConfigurationSection(key);
            if (ls == null) {
                notes.add(new Note(Level.ERROR, "layout '" + key + "' skipped: not a mapping"));
                continue;
            }
            try {
                definitions.put(key, parseDefinition(key, ls));
            } catch (final RuntimeException e) {
                notes.add(new Note(Level.ERROR, "layout '" + key + "' skipped: " + e.getMessage()));
            }
        }
        return new Source(definitions, notes);
    }

    /**
     * Reads the layout file and compiles it together with stamped definitions.
     *
     * @param stamped the stamped definitions, in precedence order
     * @return the compilation outcome
     */
    public Compiled compile(final List<LayoutDefinition> stamped) {
        return compile(read(), stamped);
    }

    /**
     * Compiles one read of the layout file together with stamped definitions.
     *
     * @param source  a read of the layout file
     * @param stamped the stamped definitions, in precedence order
     * @return the compilation outcome
     */
    public Compiled compile(final Source source, final List<LayoutDefinition> stamped) {
        final List<Note> notes = new ArrayList<>(source.notes());
        final Map<String, LayoutDefinition> definitions = new HashMap<>(source.definitions());
        for (final LayoutDefinition def : stamped) {
            if (definitions.putIfAbsent(def.key(), def) != null) {
                notes.add(new Note(Level.WARN, "stamped layout '" + def.key() + "' ignored: key already defined"));
            }
        }
        if (definitions.isEmpty()) {
            notes.add(new Note(Level.WARN, "no layout definitions present; registry is empty"));
            return new Compiled(Map.of(), 0, 0, notes);
        }

        final LayoutResolver resolver = new LayoutResolver(
                problem -> notes.add(new Note(Level.ERROR, problem)), definitions);
        final Map<String, Layout> resolved = resolver.resolve();

        final Map<String, Layout> accepted = new HashMap<>(resolved.size() * 2);
        int disabled = 0;
        int privateCount = 0;
        for (final Layout layout : resolved.values()) {
            if (layout.rule() != null && !rules.exists(layout.rule())) {
                notes.add(disabled(layout, "references unknown rule '" + layout.rule() + "'"));
                disabled++;
                continue;
            }
            if (layout.isPrivate()) {
                privateCount++;
                continue;
            }
            final String defect = layout.rule() == null ? "invocable layout has no rule"
                    : layout.measure() == null ? "invocable layout has no measure" : temporalDefect(layout);
            if (defect != null) {
                notes.add(disabled(layout, defect));
                disabled++;
                continue;
            }
            accepted.put(layout.key(), layout);
        }
        return new Compiled(accepted, privateCount, disabled + resolver.failures(), notes);
    }

    private static Note disabled(final Layout layout, final String why) {
        return new Note(Level.ERROR, "layout '" + layout.key() + "' disabled: " + why);
    }

    private LayoutDefinition parseDefinition(final String key, final ConfigurationSection ls) {
        final boolean isPrivate = key.startsWith("_");
        final String extendsKey = trimOrNull(ls.getString("extends"));
        final String rule = trimOrNull(ls.getString("rule"));
        final String reason = trimOrNull(ls.getString("reason"));

        final Object rawDuration = ls.get("duration");
        final DurationSpec duration = rawDuration == null ? null : DurationSpec.parse(String.valueOf(rawDuration).trim());

        final DurationSpec[] escalation;
        final List<?> rawEscalation = ls.getList("escalation");
        if (rawEscalation == null) {
            escalation = null;
        } else {
            escalation = new DurationSpec[rawEscalation.size()];
            for (int i = 0; i < rawEscalation.size(); i++) {
                escalation[i] = DurationSpec.parse(String.valueOf(rawEscalation.get(i)).trim());
            }
        }

        final List<String> rawAnnotations = ls.getStringList("annotations");
        final List<RawAnnotation> parsedAnnotations = new ArrayList<>(rawAnnotations.size());
        for (final String token : rawAnnotations) {
            final RawAnnotation parsed = AnnotationTokenParser.parse(token);
            final String error = annotations.validateForConfig(parsed);
            if (error != null) {
                throw new IllegalArgumentException(error);
            }
            parsedAnnotations.add(parsed);
        }

        final String rawMeasure = trimOrNull(ls.getString("measure"));
        final Measure measure = rawMeasure == null ? null : Measure.parse(rawMeasure);

        return new LayoutDefinition(key, isPrivate, extendsKey, rule, reason,
                measure, duration, escalation, parsedAnnotations);
    }

    private static String trimOrNull(final String s) {
        if (s == null) {
            return null;
        }
        final String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String temporalDefect(final Layout layout) {
        return switch (layout.measure().temporal()) {
            case INSTANTANEOUS -> layout.duration() != null
                    ? "instantaneous measure " + layout.measure() + " must not declare a duration"
                    : null;
            case TEMPORAL -> layout.duration() == null
                    ? "temporal measure " + layout.measure() + " requires a duration"
                    : null;
            case PERMANENT -> null;
        };
    }
}