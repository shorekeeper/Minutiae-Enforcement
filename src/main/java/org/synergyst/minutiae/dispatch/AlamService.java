package org.synergyst.minutiae.dispatch;

import org.synergyst.minutiae.annotation.AnnotationRegistry;
import org.synergyst.minutiae.engine.SafetyConfig;
import org.synergyst.minutiae.lang.diag.Diagnostic;
import org.synergyst.minutiae.lang.diag.Severity;
import org.synergyst.minutiae.lang.plan.Imports;
import org.synergyst.minutiae.lang.plan.Planner;
import org.synergyst.minutiae.lang.plan.RulePlan;
import org.synergyst.minutiae.lang.plan.UnitPlan;
import org.synergyst.minutiae.lang.verify.VerifyContext;
import org.synergyst.minutiae.layout.Layout;
import org.synergyst.minutiae.layout.LayoutCompiler;
import org.synergyst.minutiae.layout.LayoutDefinition;
import org.synergyst.minutiae.lifecycle.LifecycleComponent;
import org.synergyst.minutiae.lifecycle.Reloadable;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.rule.RuleRegistry;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Loader and publisher of compiled definition units.
 *
 * <p>The service scans the top level of the {@code alam} directory of the plugin data folder for {@code *.alam} sources and plans each through the full pipeline: lexing, parsing, import resolution, elaboration, compile-time evaluation, verification, and lowering. Verification runs against the rule registry, the annotation model, and the grants of the system actor. Sources in subdirectories are not planned as units; they are reachable only through an {@code import} and serve as libraries. Every diagnostic is logged with its source, position, stable code, and snippet. A source that fails any phase is rejected whole; the planner never yields a partial plan.
 *
 * <h2>Layouts</h2>
 * <p>A sanction a verdict issues under a layout is verified against that layout, and the layouts depend on the units themselves, since a unit may stamp layouts. A load therefore runs in two phases. Every unit is planned without layouts first. The layouts are then compiled, by the compiler the layout registry itself publishes from, out of the layout file and the definitions stamped by the units still standing, and the layout uses of each unit are checked against them. A unit that fails is rejected, and since its stamped layouts leave with it, the layouts are compiled again and the remaining units checked again until no unit fails. Each round rejects at least one unit, so the number of rounds is bounded by the number of units.
 *
 * <p>Two products are published: the accepted unit plans, consumed by the dispatch engine, and the aggregate stamped layout definitions, consumed by the layout registry through its stamped-definition supplier. Layout keys are deduplicated across units at publication: the first producer wins and every later collision is reported and dropped, so key ownership is deterministic in file-name order.
 *
 * <p>Boot and reload differ in one respect. At boot a rejected unit is skipped and its siblings are published, since there is no earlier state to fall back on. On reload a single rejected unit fails the whole reload and the previously published products stay in effect, so an edit that does not compile never disarms rules that were armed.
 *
 * <p>Both products are published through volatile fields assigned wholesale and are safe for concurrent read. The service holds no platform references.
 */
public final class AlamService implements LifecycleComponent, Reloadable {

    private static final String DIRECTORY = "alam";
    private static final String EXTENSION = ".alam";

    /** The outcome of one scan of the definitions directory. */
    private record Loaded(List<UnitPlan> plans, List<LayoutDefinition> layouts,
                          int files, int rejected, int warnings) {

        static final Loaded EMPTY = new Loaded(List.of(), List.of(), 0, 0, 0);
    }

    /** A unit that passed the first phase: its file name, its text, and its planning result. */
    private record Candidate(String name, String source, Planner.Result result) {
    }

    private final KernelLogger log;
    private final File dataFolder;
    private final RuleRegistry rules;
    private final AnnotationRegistry annotations;
    private final Supplier<SafetyConfig> safety;
    private final LayoutCompiler compiler;

    private volatile List<UnitPlan> plans = Collections.emptyList();
    private volatile List<LayoutDefinition> stampedLayouts = Collections.emptyList();

    /**
     * Creates the service.
     *
     * @param log         diagnostic logger
     * @param dataFolder  the plugin data folder
     * @param rules       the rule registry citations are verified against
     * @param annotations the annotation model sanction descriptors are verified against
     * @param safety      supplies the safety posture, whose system actor bounds what a descriptor may request
     * @param compiler    the layout compiler, through which the layouts are derived for verification
     */
    public AlamService(final KernelLogger log, final File dataFolder, final RuleRegistry rules,
                       final AnnotationRegistry annotations, final Supplier<SafetyConfig> safety,
                       final LayoutCompiler compiler) {
        this.log = log;
        this.dataFolder = dataFolder;
        this.rules = rules;
        this.annotations = annotations;
        this.safety = safety;
        this.compiler = compiler;
    }

    @Override
    public String tag() {
        return "alam";
    }

    @Override
    public void boot() {
        publish(load());
    }

    @Override
    public String reloadTag() {
        return "alam";
    }

    @Override
    public void reload() {
        final Loaded loaded = load();
        if (loaded.rejected() > 0) {
            throw new IllegalStateException(loaded.rejected()
                    + " unit(s) rejected; the previously published plans stay in effect");
        }
        publish(loaded);
    }

    @Override
    public void shutdown() {
        this.plans = Collections.emptyList();
        this.stampedLayouts = Collections.emptyList();
    }

    /**
     * Plans one source of the definitions directory without publishing anything.
     *
     * <p>The source is checked against the layouts as they would stand with it: the layout file, the definitions stamped by the other published units, and its own. The method reads files and must not be invoked on the server main thread.
     *
     * @param file the path of the source relative to the definitions directory
     * @return the planning result, or null when the path leaves the directory, lacks the definition extension, or does not name a readable file
     */
    public Planner.Result validate(final String file) {
        final Path base = new File(dataFolder, DIRECTORY).toPath().toAbsolutePath().normalize();
        final Path target = base.resolve(file).normalize();
        if (!file.endsWith(EXTENSION) || !target.startsWith(base) || !Files.isRegularFile(target)) {
            return null;
        }
        final String source;
        try {
            source = Files.readString(target);
        } catch (final IOException e) {
            return null;
        }
        final Planner.Result planned = Planner.plan(file, source, rules::exists, loader(base), context());
        if (!planned.ok()) {
            return planned;
        }
        // The stamped definitions keep the order of the published units, with this source standing in for its published counterpart, so key ownership matches what a load would decide.
        final List<LayoutDefinition> stamped = new ArrayList<>();
        boolean replaced = false;
        for (final UnitPlan published : plans) {
            if (published.origin().equals(file)) {
                stamped.addAll(planned.plan().layouts());
                replaced = true;
            } else {
                stamped.addAll(published.layouts());
            }
        }
        if (!replaced) {
            stamped.addAll(planned.plan().layouts());
        }
        final Map<String, Layout> view = compiler.compile(stamped).invocable();
        return Planner.bind(planned, source, context().withLayouts(view::get));
    }

    /** Returns the origins of the accepted units, in file-name order. */
    public List<String> origins() {
        final List<String> out = new ArrayList<>(plans.size());
        for (final UnitPlan p : plans) {
            out.add(p.origin());
        }
        return out;
    }

    /** Returns the accepted unit plans, in file-name order. */
    public List<UnitPlan> plans() {
        return plans;
    }

    /** Returns the aggregate stamped layout definitions, deduplicated by key. */
    public List<LayoutDefinition> stampedLayouts() {
        return stampedLayouts;
    }

    /** Returns the total number of rule plans across accepted units. */
    public int ruleCount() {
        int n = 0;
        for (final UnitPlan p : plans) {
            n += p.ruleCount();
        }
        return n;
    }

    /** Enumerates every armed rule across accepted units, per automaton. */
    public List<ArmedRule> armedRules() {
        final List<ArmedRule> out = new ArrayList<>();
        for (final UnitPlan unit : plans) {
            for (final Map.Entry<String, List<RulePlan>> e : unit.automata().entrySet()) {
                for (final RulePlan plan : e.getValue()) {
                    out.add(new ArmedRule(e.getKey(), unit.priorities().getOrDefault(e.getKey(), 0),
                            plan, unit.interp()));
                }
            }
        }
        return List.copyOf(out);
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private VerifyContext context() {
        return new VerifyContext(annotations.catalog(), annotations.matrix(),
                safety.get().systemActor().predicate(), rules::limitationMs);
    }

    /**
     * Builds the import loader. Imports resolve relative to the definitions directory and are confined to it; the planner has already rejected paths that could escape, so the normalised-prefix check is defence in depth.
     */
    private Imports.Loader loader(final Path base) {
        return path -> {
            final Path target = base.resolve(path).normalize();
            if (!target.startsWith(base) || !Files.isRegularFile(target)) {
                return null;
            }
            try {
                return Files.readString(target);
            } catch (final IOException e) {
                log.warn("alam", "import '%s' unreadable: %s", path, e.getMessage());
                return null;
            }
        };
    }

    private Loaded load() {
        final File dir = new File(dataFolder, DIRECTORY);
        if (!dir.isDirectory()) {
            if (dir.mkdirs()) {
                log.trace("alam", "created empty definitions directory '%s'", DIRECTORY);
            }
            log.info("alam", "no definitions present; language layer idle");
            return Loaded.EMPTY;
        }
        final File[] files = dir.listFiles((d, n) -> n.endsWith(EXTENSION));
        if (files == null || files.length == 0) {
            log.info("alam", "no '*%s' definitions in '%s'; language layer idle", EXTENSION, DIRECTORY);
            return Loaded.EMPTY;
        }
        // Deterministic load order fixes layout-key ownership across units.
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));

        final Imports.Loader loader = loader(dir.toPath().toAbsolutePath().normalize());
        final VerifyContext context = context();
        List<Candidate> live = new ArrayList<>(files.length);
        int rejected = 0;
        int warnings = 0;

        // First phase: every unit by itself, without layouts.
        for (final File file : files) {
            final String source;
            try {
                source = Files.readString(file.toPath());
            } catch (final IOException e) {
                log.error("alam", e, "failed to read '%s'; skipped", file.getName());
                rejected++;
                continue;
            }
            final Planner.Result result = Planner.plan(file.getName(), source, rules::exists, loader, context);
            warnings += report(file.getName(), result.diagnostics(), 0);
            if (!result.ok()) {
                rejected++;
                log.error("alam", "unit '%s' rejected; no rule of this unit is armed", file.getName());
                continue;
            }
            live.add(new Candidate(file.getName(), source, result));
        }

        // Second phase: the layout uses of the standing units against the layouts those units and the layout file yield. The file is read once, so every round judges against the same definitions.
        final LayoutCompiler.Source fileLayouts = compiler.read();
        while (true) {
            final Map<String, Layout> view = compiler.compile(fileLayouts, stampedOf(live, false)).invocable();
            final VerifyContext bound = context.withLayouts(view::get);
            final List<Candidate> kept = new ArrayList<>(live.size());
            final List<Planner.Result> results = new ArrayList<>(live.size());
            for (final Candidate c : live) {
                final Planner.Result r = Planner.bind(c.result(), c.source(), bound);
                if (r.ok()) {
                    kept.add(c);
                    results.add(r);
                    continue;
                }
                warnings += report(c.name(), r.diagnostics(), c.result().diagnostics().size());
                log.error("alam", "unit '%s' rejected; no rule of this unit is armed", c.name());
                rejected++;
            }
            if (kept.size() == live.size()) {
                // Warnings of the binding are logged for the stable round only; an earlier round would repeat them.
                for (int i = 0; i < kept.size(); i++) {
                    warnings += report(kept.get(i).name(), results.get(i).diagnostics(),
                            kept.get(i).result().diagnostics().size());
                }
                break;
            }
            live = kept;
        }

        final List<UnitPlan> accepted = new ArrayList<>(live.size());
        for (final Candidate c : live) {
            accepted.add(c.result().plan());
        }
        return new Loaded(List.copyOf(accepted), List.copyOf(stampedOf(live, true)), files.length, rejected, warnings);
    }

    /** Collects the stamped layouts of units in order, the first producer of a key winning; a dropped key is logged when {@code report} is set. */
    private List<LayoutDefinition> stampedOf(final List<Candidate> units, final boolean report) {
        final List<LayoutDefinition> layouts = new ArrayList<>();
        final Set<String> keys = new HashSet<>();
        for (final Candidate c : units) {
            for (final LayoutDefinition def : c.result().plan().layouts()) {
                if (keys.add(def.key())) {
                    layouts.add(def);
                } else if (report) {
                    log.warn("alam", "%s: stamped layout '%s' dropped: key already stamped by an earlier unit",
                            c.name(), def.key());
                }
            }
        }
        return layouts;
    }

    /** Logs the diagnostics of a unit from an index on and returns the number of warnings among them. */
    private int report(final String name, final List<Diagnostic> diagnostics, final int from) {
        int warnings = 0;
        for (int i = from; i < diagnostics.size(); i++) {
            final Diagnostic d = diagnostics.get(i);
            final boolean error = d.severity() == Severity.ERROR;
            if (error) {
                log.error("alam", "%s: %s", name, d.render());
            } else {
                warnings++;
                log.warn("alam", "%s: %s", name, d.render());
            }
            if (d.snippet() != null) {
                // The console is monospaced, so the caret line lands under the reported column.
                for (final String line : d.snippet().split("\n")) {
                    if (error) {
                        log.error("alam", "    %s", line);
                    } else {
                        log.warn("alam", "    %s", line);
                    }
                }
            }
        }
        return warnings;
    }

    private void publish(final Loaded loaded) {
        this.plans = loaded.plans();
        this.stampedLayouts = loaded.layouts();

        int ruleCount = 0;
        int automatonCount = 0;
        for (final UnitPlan p : loaded.plans()) {
            ruleCount += p.ruleCount();
            automatonCount += p.automata().size();
        }
        log.info("alam", "planned %d unit(s): %d accepted, %d rejected, %d automaton(a),"
                        + " %d rule plan(s), %d layout(s) stamped, %d warning(s)",
                loaded.files(), loaded.plans().size(), loaded.rejected(), automatonCount,
                ruleCount, loaded.layouts().size(), loaded.warnings());
    }
}