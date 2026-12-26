package org.synergyst.minutiae.resolve;

import org.synergyst.minutiae.annotation.RawAnnotation;
import org.synergyst.minutiae.measure.Measure;
import org.synergyst.minutiae.time.DurationSpec;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A fully resolved, execution-ready sanction description.
 *
 * <p>When {@code amendId} is non-zero the description targets an existing sanction for modification rather than the issuance of a new one; in that case {@code measure} is null, only {@code rule}, {@code reason}, {@code duration} and {@code counts} are meaningful, and the three groups carry their empty constants, except for the evidence stated with the amendment. When {@code weaveParent} is non-zero the new sanction is joined under the named parent case.
 *
 * <p>The scalar components describe what is imposed. The three groups describe how: {@link Windows} holds every span that defers, bounds, or schedules something around the sanction, {@link Attribution} holds who and what the sanction is credited to, and {@link Flags} holds the switches of the issuance itself.
 *
 * @param target             target player name
 * @param layoutKey          originating layout key, or null
 * @param measure            resolved measure, or null for an amend
 * @param rule               primary rule identifier, or null
 * @param counts             additional cited rule identifiers, never null
 * @param reason             resolved reason, or null
 * @param duration           base duration prior to escalation
 * @param durationOverridden whether an explicit {@code duration=} override applied
 * @param escalation         escalation ladder from the originating layout, empty when none
 * @param mask               implication-expanded behavioural annotation mask
 * @param explicit           effective explicit behavioural annotations by name, in application order
 * @param warnFirst          warning quota before the measure applies, or zero
 * @param amendId            sanction to amend, or zero for issuance
 * @param weaveParent        joinder parent sanction identifier, or zero
 * @param windows            spans around the sanction
 * @param attribution        credit and routing of the sanction
 * @param flags              switches of the issuance
 */
public record ResolvedSanction(String target,
                               String layoutKey,
                               Measure measure,
                               String rule,
                               List<String> counts,
                               String reason,
                               DurationSpec duration,
                               boolean durationOverridden,
                               List<DurationSpec> escalation,
                               long mask,
                               Map<String, RawAnnotation> explicit,
                               int warnFirst,
                               long amendId,
                               long weaveParent,
                               Windows windows,
                               Attribution attribution,
                               Flags flags) {

    public ResolvedSanction {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(explicit, "explicit");
        Objects.requireNonNull(windows, "windows");
        Objects.requireNonNull(attribution, "attribution");
        Objects.requireNonNull(flags, "flags");
        counts = List.copyOf(counts);
        escalation = List.copyOf(escalation);
    }

    /**
     * Spans that defer, bound, or schedule something around a sanction. Every component is null when the sanction declares none.
     *
     * @param stay      deferral of activation by time
     * @param backdate  offset by which the issue time is moved into the past
     * @param decay     span after which the sanction leaves precedent
     * @param probation span during which a repeat offence is aggravated
     * @param suspend   span during which a further sanction under the same rule activates this one
     * @param review    offset of the mandatory staff review
     * @param expunge   offset of removal from docket visibility
     * @param tariff    minimum-duration floor
     */
    public record Windows(DurationSpec stay, DurationSpec backdate, DurationSpec decay, DurationSpec probation,
                          DurationSpec suspend, DurationSpec review, DurationSpec expunge, DurationSpec tariff) {

        /** The group of a sanction that declares no span. */
        public static final Windows NONE = new Windows(null, null, null, null, null, null, null, null);
    }

    /**
     * Credit and routing of a sanction.
     *
     * @param staff     staff attribution override, or null to attribute the issuer
     * @param link      external reference, or null
     * @param note      internal case note never shown to the subject, or null
     * @param channels  notification channel names, empty when no notification is requested
     * @param departure stated ground for a duration outside the layout guideline, or null when none is stated
     * @param exhibit   evidence stated with the sanction
     */
    public record Attribution(String staff, String link, String note, List<String> channels, String departure,
                              Exhibit exhibit) {

        /** The group of a sanction that overrides nothing and notifies nobody. */
        public static final Attribution NONE = new Attribution(null, null, null, List.of(), null, Exhibit.NONE);

        public Attribution {
            Objects.requireNonNull(exhibit, "exhibit");
            channels = List.copyOf(channels);
        }
    }

    /**
     * Evidence stated with a sanction.
     *
     * @param url  location of the evidence, or null when none is stated
     * @param type operator-chosen label of the evidence kind, empty when none is given
     * @param due  whether evidence is demanded and none is stated; arises only for an amendment, which a record already on file satisfies
     */
    public record Exhibit(String url, String type, boolean due) {

        /** No evidence stated and none demanded. */
        public static final Exhibit NONE = new Exhibit(null, "", false);

        public Exhibit {
            Objects.requireNonNull(type, "type");
        }
    }

    /**
     * Switches of an issuance.
     *
     * @param dryRun      whether the sanction is resolved and reported without effect
     * @param provisional whether the sanction is a provisional holding action
     * @param appealable  whether the sanction may be appealed
     * @param now         whether the warn-first gate is bypassed
     * @param escalate    whether precedent escalation is engaged
     * @param consecutive whether the term is appended to the term of the same measure the subject is under, rather than run beside it
     */
    public record Flags(boolean dryRun, boolean provisional, boolean appealable, boolean now, boolean escalate,
                        boolean consecutive) {

        /** The switches of a sanction that names none: appealable, and nothing else. */
        public static final Flags DEFAULT = new Flags(false, false, true, false, false, false);
    }
}