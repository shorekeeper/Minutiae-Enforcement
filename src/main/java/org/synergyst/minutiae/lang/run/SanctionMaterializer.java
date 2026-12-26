package org.synergyst.minutiae.lang.run;

import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.command.parse.ParsedCommand;
import org.synergyst.minutiae.engine.EventFacts;
import org.synergyst.minutiae.lang.eval.Value;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Materialises a sanction descriptor into the command surface consumed by the shared resolver.
 *
 * <p>Routing every automatically produced sanction through the resolver guarantees that it undergoes the identical relationship, temporal, and permission checks applied to a manually typed command. The materialiser therefore translates descriptor fields into the resolver's own vocabulary rather than bypassing it:
 * <ul>
 *   <li>a non-blank {@code layout} becomes the layout selector; the layout then supplies the primary rule, the reason, the base duration, the ladder, and its own annotations;</li>
 *   <li>{@code cite} entries become {@code count} directives; without a layout the resolver promotes the first to the primary rule, with a layout they are additional provisions;</li>
 *   <li>{@code measure} becomes a {@code measure} directive without a layout and a {@code commute} directive with one: the resolver rejects {@code measure} beside a layout, while {@code commute} to the layout's own measure is a no-op and to another measure is gated by the commutation grants of the issuing actor;</li>
 *   <li>{@code Duration::Fixed} becomes a {@code duration} override, which with a layout also disengages the layout ladder; {@code Duration::Permanent} emits nothing, leaving the span to the measure's temporal class or to the layout;</li>
 *   <li>{@code Escalation::Steps} becomes the {@code escalate} directive; the ladder contents are not transported, since the only ladder the resolver knows is the layout's;</li>
 *   <li>each annotation variant becomes its surface token; {@code Annotation::Reason} becomes the {@code reason} override;</li>
 *   <li>{@code Attribution::Staff} becomes an {@code as} directive; {@code Attribution::System} is signalled to the caller, which attributes the sanction to the configured system actor;</li>
 *   <li>{@code DryRun::Forced} is signalled to the caller, which combines it with the arming posture of the owning automaton.</li>
 * </ul>
 *
 * <p>The target token is the subject's display name when the descriptor targets the triggering subject, because the command surface resolves players by name; a descriptor targeting a different account falls back to the canonical UUID string, which the resolver treats as an exact token.
 *
 * <p>The materialiser is stateless, performs no I/O, and never throws for a descriptor that passed compilation: every field it reads is mandatory and typed by construction.
 */
public final class SanctionMaterializer {

    /**
     * A materialised sanction ready for resolution.
     *
     * @param command           the command-surface structure
     * @param systemAttribution whether attribution falls to the system actor
     * @param forcedDryRun      whether the descriptor forces dry-run
     */
    public record Materialized(ParsedCommand command,
                               boolean systemAttribution,
                               boolean forcedDryRun) {
    }

    private SanctionMaterializer() {
    }

    /**
     * Materialises one sanction descriptor.
     *
     * @param sanction the descriptor record produced by a verdict
     * @param facts    the facts of the completing event, used for target name resolution
     * @return the materialised sanction
     */
    public static Materialized materialize(final Value.RecordV sanction, final EventFacts facts) {
        final List<RawAnnotation> annotations = new ArrayList<>(8);
        final Map<String, String> overrides = new LinkedHashMap<>(2);

        final String layout = ((Value.TextV) sanction.field("layout")).value().trim();
        final String layoutKey = layout.isEmpty() ? null : layout;

        // Citations: every cited rule becomes a count directive in order.
        for (final Value cited : ((Value.ListV) sanction.field("cite")).items()) {
            annotations.add(directive("count", ((Value.RuleIdV) cited).id()));
        }

        // Measure: the constructor name equals the runtime measure name. Beside a layout the measure travels as a commutation, the only form the resolver admits there.
        final Value.VariantV measure = (Value.VariantV) sanction.field("measure");
        annotations.add(directive(layoutKey == null ? "measure" : "commute", measure.ctor()));

        // Duration: only a fixed finite span is transported explicitly.
        final Value.VariantV duration = (Value.VariantV) sanction.field("duration");
        if (duration.ctor().equals("Fixed")) {
            final DurationSpec d = ((Value.DurV) duration.field(0)).value();
            overrides.put("duration", d.format());
        }

        // Escalation: presence of a ladder engages the escalate directive.
        final Value.VariantV escalation = (Value.VariantV) sanction.field("escalation");
        if (escalation.ctor().equals("Steps")) {
            annotations.add(flag("escalate"));
        }

        boolean systemAttribution = false;
        final Value.VariantV attribution = (Value.VariantV) sanction.field("attribution");
        if (attribution.ctor().equals("Staff")) {
            annotations.add(directive("as", ((Value.TextV) attribution.field(0)).value()));
        } else {
            systemAttribution = true;
        }

        final Value.VariantV dryRun = (Value.VariantV) sanction.field("dry_run");
        final boolean forced = dryRun.ctor().equals("Forced");

        for (final Value item : ((Value.ListV) sanction.field("annotations")).items()) {
            final Value.VariantV a = (Value.VariantV) item;
            if (a.ctor().equals("Reason")) {
                overrides.put("reason", ((Value.TextV) a.field(0)).value());
                continue;
            }
            final RawAnnotation token = annotationToken(a);
            if (token != null) {
                annotations.add(token);
            }
        }

        final String target = targetToken(sanction, facts);
        return new Materialized(
                new ParsedCommand(target, layoutKey, annotations, overrides),
                systemAttribution, forced);
    }

    /**
     * Returns the surface annotation name a descriptor annotation constructor materialises to.
     *
     * @param ctor the constructor name of the annotation sum
     * @return the annotation name without the sigil, or null for a constructor that materialises to an override rather than an annotation
     */
    public static String annotationName(final String ctor) {
        return switch (ctor) {
            case "Notify" -> "notify";
            case "Evidence" -> "evidence";
            case "Escalate" -> "escalate";
            case "Silent" -> "silent";
            case "Shadow" -> "shadow";
            case "Ghost" -> "ghost";
            case "Rubberband" -> "rubberband";
            case "Transcript" -> "transcript";
            case "Link" -> "link";
            case "Depart" -> "depart";
            case "WarnFirst" -> "warn-first";
            case "Decay" -> "decay";
            case "Stay" -> "stay";
            case "Tariff" -> "tariff";
            case "Probation" -> "probation";
            default -> null;
        };
    }

    /**
     * Renders one annotation variant as its surface token. Verification uses the same rendering, so the token validated at load is the token issued at dispatch.
     *
     * @param a the annotation variant, with every field present
     * @return the token, or null for a variant that materialises to an override
     */
    public static RawAnnotation annotationToken(final Value.VariantV a) {
        final String name = annotationName(a.ctor());
        if (name == null) {
            return null;
        }
        if (a.fields().isEmpty()) {
            return flag(name);
        }
        return directive(name, switch (a.field(0)) {
            case Value.TextV t -> t.value();
            case Value.IntV i -> Long.toString(i.value());
            case Value.DurV d -> d.value().format();
            // The annotation sum carries text, integer, and duration parameters only.
            default -> throw new IllegalStateException(a.ctor());
        });
    }

    private static String targetToken(final Value.RecordV sanction, final EventFacts facts) {
        final String uuid = ((Value.TextV) sanction.field("target")).value();
        final String subjectUuid = facts.subject() == null ? "" : facts.subject().toString();
        if (uuid.equals(subjectUuid) && facts.subjectName() != null
                && !facts.subjectName().isEmpty()) {
            return facts.subjectName();
        }
        return uuid;
    }

    private static RawAnnotation flag(final String name) {
        return new RawAnnotation(false, name, List.of(), Map.of());
    }

    private static RawAnnotation directive(final String name, final String value) {
        return new RawAnnotation(false, name, List.of(value), Map.of());
    }
}