package org.synergyst.minutiae.message;

import org.synergyst.minutiae.measure.Measure;

/**
 * Enumeration of every user-facing message.
 *
 * <p>Each constant binds a stable dotted path used to locate its template within a bundle configuration. The enum ordinal serves as a dense array index for template storage in {@link MessageBundle}, avoiding a map lookup on the send path. The documented placeholders name the MiniMessage tags a template may reference; callers supply matching resolvers.
 *
 * <p>Enum declaration order is not persisted and may be freely reordered; only the path strings are contractual.
 */
public enum MessageKey {

    /** Message prefix, injected into other templates via the {@code <prefix>} tag. Placeholders: none. */
    PREFIX("prefix"),

    /** Command parse failure. Placeholders: {@code error}. */
    ERROR_PARSE("error.parse"),
    /** Command resolution failure. Placeholders: {@code error}. */
    ERROR_RESOLVE("error.resolve"),
    /** Sanction execution failure. Placeholders: {@code error}. */
    ERROR_ENFORCE_FAILED("error.enforce-failed"),

    /** Tokeniser: unterminated double quote. Placeholders: none. */
    PARSE_UNTERMINATED_QUOTE("parse.unterminated-quote"),
    /** Tokeniser: closing parenthesis without an opener. Placeholders: {@code offset}. */
    PARSE_UNBALANCED_CLOSE("parse.unbalanced-close"),
    /** Tokeniser: unclosed opening parentheses. Placeholders: {@code count}. */
    PARSE_UNCLOSED_OPEN("parse.unclosed-open"),
    /** Parser: more than one layout selector. Placeholders: none. */
    PARSE_MULTIPLE_LAYOUTS("parse.multiple-layouts"),
    /** Parser: empty layout selector. Placeholders: none. */
    PARSE_EMPTY_LAYOUT("parse.empty-layout"),
    /** Parser: malformed annotation token. Placeholders: {@code token}, {@code error}. */
    PARSE_MALFORMED_ANNOTATION("parse.malformed-annotation"),
    /** Parser: override with an empty key. Placeholders: {@code token}. */
    PARSE_EMPTY_OVERRIDE_KEY("parse.empty-override-key"),
    /** Parser: duplicate override key. Placeholders: {@code key}. */
    PARSE_DUPLICATE_OVERRIDE("parse.duplicate-override"),
    /** Parser: bare token after the target. Placeholders: {@code token}, {@code target}. */
    PARSE_UNEXPECTED_TOKEN("parse.unexpected-token"),
    /** Parser: no target token. Placeholders: none. */
    PARSE_NO_TARGET("parse.no-target"),


    /** Generic command-framework failure. Placeholders: {@code error}. */
    ERROR_COMMAND("error.command"),
    /** Weave parent missing during execution. Placeholders: {@code id}. */
    ERROR_WEAVE_PARENT_NOT_FOUND("error.weave-parent-not-found"),

    /** Target account could not be resolved. Placeholders: {@code target}. */
    ERROR_UNKNOWN_TARGET("error.unknown-target"),
    /** A sanction under the same rule was issued to the subject within the repeat window. Placeholders: {@code id}, {@code rule}. */
    ERROR_DOUBLE_JEOPARDY("error.double-jeopardy"),
    /** The sender is the subject of the sanction they ask to lift, change, reopen to appeal, or alter the evidence of. Placeholders: {@code id}. */
    ERROR_OWN_SANCTION("error.own-sanction"),
    /** The sanction is contested in a pending appeal and its record stands still. Placeholders: {@code id}, {@code appeal}. */
    ERROR_HOLD("error.hold"),

    /** Evidence recorded against a sanction. Placeholders: {@code id}, {@code evidence}. */
    EVIDENCE_ADDED("evidence.added"),
    /** Evidence record removed. Placeholders: {@code id}, {@code evidence}. */
    EVIDENCE_REMOVED("evidence.removed"),
    /** Removed evidence record returned to the file. Placeholders: {@code id}, {@code evidence}. */
    EVIDENCE_RESTORED("evidence.restored"),
    /** Evidence record erased together with its link. Placeholders: {@code id}, {@code evidence}. */
    EVIDENCE_PURGED("evidence.purged"),
    /** A purge was asked for by a sender other than the console. Placeholders: none. */
    EVIDENCE_PURGE_CONSOLE("evidence.purge-console"),
    /** The sanction holds no such evidence record. Placeholders: {@code id}, {@code evidence}. */
    EVIDENCE_NOT_FOUND("evidence.not-found"),
    /** Malformed evidence link or kind label. Placeholders: {@code value}. */
    EVIDENCE_INVALID("evidence.invalid"),
    /** Evidence listing header. Placeholders: {@code id}, {@code count}. */
    EVIDENCE_HEADER("evidence.header"),
    /** Evidence listing without records. Placeholders: none. */
    EVIDENCE_EMPTY("evidence.empty"),
    /** One evidence record. Placeholders: {@code evidence}, {@code type}, {@code url}, {@code actor}, {@code when}. */
    EVIDENCE_ENTRY("evidence.entry"),
    /** One removed evidence record. Placeholders: {@code evidence}, {@code type}, {@code url}, {@code actor}, {@code when}. */
    EVIDENCE_ENTRY_REMOVED("evidence.entry-removed"),
    /** The sender may not remove evidence they added. Placeholders: none. */
    EVIDENCE_DENY_OWN("evidence.deny-own"),
    /** The sender may not remove evidence added by another. Placeholders: {@code actor}. */
    EVIDENCE_DENY_FOREIGN("evidence.deny-foreign"),
    /** The author of the evidence is not junior to the sender. Placeholders: {@code actor}, {@code rank}. */
    EVIDENCE_DENY_RANK("evidence.deny-rank"),

    /** How a sanction awaiting a second signature comes into force. Placeholders: {@code id}. */
    COSIGN_HINT("cosign.hint"),
    /** Second signature given. Placeholders: {@code id}, {@code target}, {@code measure}. */
    COSIGN_DONE("cosign.done"),
    /** The sanction awaits no second signature. Placeholders: {@code id}. */
    COSIGN_NOT_DUE("cosign.not-due"),
    /** The sender issued the sanction and cannot give its second signature. Placeholders: {@code id}. */
    COSIGN_OWN("cosign.own"),

    /** Status fragment: sanction is active. Placeholders: none. */
    STATUS_ACTIVE("status.active"),
    /** Status fragment: sanction is inactive. Placeholders: none. */
    STATUS_INACTIVE("status.inactive"),
    /** Status fragment: sanction is stayed and pending. Placeholders: none. */
    STATUS_STAYED("status.stayed"),
    /** Status fragment: sanction was lifted. Placeholders: {@code actor}. */
    STATUS_LIFTED("status.lifted"),
    /** Sanction is in force until an expiry that has elapsed. Placeholders: none. */
    STATUS_EXPIRED("status.expired"),
    /** Sanction is a recorded suspended sentence. Placeholders: none. */
    STATUS_SUSPENDED("status.suspended"),
    /** Sanction awaits a second signature and is not in force. Placeholders: none. */
    STATUS_UNSIGNED("status.unsigned"),

    /** Duration fragment: permanent sanction. Placeholders: none. */
    DURATION_PERMANENT("duration.permanent"),
    /** Duration fragment: expired sanction. Placeholders: none. */
    DURATION_EXPIRED("duration.expired"),
    /** Duration fragment: no applicable duration. Placeholders: none. */
    DURATION_NONE("duration.none"),
    /** Text placed between two units of a localised duration. Placeholders: none. */
    DURATION_SEPARATOR("duration.separator"),
    /** Week unit of a localised duration. Placeholders: {@code n}; a template without it is a suffix that follows the count. */
    DURATION_UNIT_WEEKS("duration.unit.weeks"),
    /** Day unit of a localised duration. Placeholders: {@code n}; a template without it is a suffix that follows the count. */
    DURATION_UNIT_DAYS("duration.unit.days"),
    /** Hour unit of a localised duration. Placeholders: {@code n}; a template without it is a suffix that follows the count. */
    DURATION_UNIT_HOURS("duration.unit.hours"),
    /** Minute unit of a localised duration. Placeholders: {@code n}; a template without it is a suffix that follows the count. */
    DURATION_UNIT_MINUTES("duration.unit.minutes"),
    /** Second unit of a localised duration. Placeholders: {@code n}; a template without it is a suffix that follows the count. */
    DURATION_UNIT_SECONDS("duration.unit.seconds"),

    /** Kind permission denied. Placeholders: {@code kind}. */
    LIFT_DENY_KIND("lift.deny-kind"),
    /** Foreign-lift permission denied. Placeholders: {@code staff}. */
    LIFT_DENY_FOREIGN("lift.deny-foreign"),
    /** Blocking-measure lift permission denied. Placeholders: {@code measure}. */
    LIFT_DENY_BLOCKING("lift.deny-blocking"),
    /** Annotation not admissible on a lift. Placeholders: {@code name}. */
    LIFT_UNKNOWN_TOKEN("lift.unknown-token"),
    /** Probation is incompatible with a vacate. Placeholders: none. */
    LIFT_PROBATION_VACATE("lift.probation-vacate"),
    /** Dry-run lift preview line. Placeholders: {@code id}, {@code target}, {@code measure}, {@code kind}. */
    LIFT_PREVIEW("lift.preview"),
    /** Dry-run cascade extent line. Placeholders: {@code count}. */
    LIFT_PREVIEW_CASCADE("lift.preview-cascade"),
    /** Cascade completion summary. Placeholders: {@code count}. */
    LIFT_CASCADE_DONE("lift.cascade-done"),
    /** Bulk lift preview. Placeholders: {@code count}, {@code value}. */
    LIFT_BULK_PREVIEW("lift.bulk-preview"),
    /** Bulk lift with nothing to lift. Placeholders: {@code value}. */
    LIFT_BULK_EMPTY("lift.bulk-empty"),
    /** Bulk lift completion. Placeholders: {@code count}, {@code value}. */
    LIFT_BULK_DONE("lift.bulk-done"),
    /** Lift notification. Placeholders: {@code staff}, {@code rank}, {@code target}, {@code measure}, {@code id}, {@code kind}. */
    NOTIFY_LIFT("notify.lift"),
    /** Unlift confirmation. Placeholders: {@code id}, {@code target}. */
    UNLIFT_SUCCESS("unlift.success"),
    /** Unlift target is not lifted. Placeholders: {@code id}. */
    UNLIFT_NOT_LIFTED("unlift.not-lifted"),

    /** Layout fragment shown for a manually issued sanction. Placeholders: none. */
    SANCTION_LAYOUT_MANUAL("sanction.layout-manual"),
    /** Implied-annotation fragment on the flags line. Placeholders: {@code name}. */
    SANCTION_FLAG_IMPLIED("sanction.flag-implied"),

    /** Lift reason recorded when an accepted appeal lifts the sanction. Placeholders: none. */
    APPEAL_LIFT_REASON("appeal.lift-reason"),

    /** Layout reason fallback when the rule description is inherited. Placeholders: none. */
    DIAG_LAYOUT_REASON_INHERITED("diag.layout.reason-inherited"),


    /** Display name of the WARN measure. Placeholders: none. */
    MEASURE_WARN("measure.warn"),
    /** Display name of the CENSURE measure. Placeholders: none. */
    MEASURE_CENSURE("measure.censure"),
    /** Display name of the MUTE measure. Placeholders: none. */
    MEASURE_MUTE("measure.mute"),
    /** Display name of the KICK measure. Placeholders: none. */
    MEASURE_KICK("measure.kick"),
    /** Display name of the QUARANTINE measure. Placeholders: none. */
    MEASURE_QUARANTINE("measure.quarantine"),
    /** Display name of the SUSPENSION measure. Placeholders: none. */
    MEASURE_SUSPENSION("measure.suspension"),
    /** Display name of the CUSTODY measure. Placeholders: none. */
    MEASURE_CUSTODY("measure.custody"),

    /** Resolve diagnostics. Each carries its own prefix and styling. */
    RESOLVE_DIRECTIVE_NEGATED("resolve.directive-negated"),
    RESOLVE_DUPLICATE_DIRECTIVE("resolve.duplicate-directive"),
    RESOLVE_COUNT_UNKNOWN_RULE("resolve.count-unknown-rule"),
    RESOLVE_WAIVE_UNKNOWN("resolve.waive-unknown"),
    RESOLVE_UNHANDLED_DIRECTIVE("resolve.unhandled-directive"),
    RESOLVE_AMEND_CONFLICT("resolve.amend-conflict"),
    RESOLVE_TARIFF_TEMPORAL("resolve.tariff-temporal"),
    RESOLVE_UNKNOWN_LAYOUT("resolve.unknown-layout"),
    RESOLVE_UNKNOWN_ANNOTATION("resolve.unknown-annotation"),
    RESOLVE_NO_PERMISSION("resolve.no-permission"),
    RESOLVE_REMAND_STANDALONE("resolve.remand-standalone"),
    RESOLVE_MEASURE_COMMUTE_EXCLUSIVE("resolve.measure-commute-exclusive"),
    RESOLVE_NOTHING_TO_COMMUTE("resolve.nothing-to-commute"),
    RESOLVE_LAYOUT_HAS_MEASURE("resolve.layout-has-measure"),
    RESOLVE_NO_MEASURE("resolve.no-measure"),
    RESOLVE_COMMUTE_MITIGATE("resolve.commute-mitigate"),
    RESOLVE_COMMUTE_AGGRAVATE("resolve.commute-aggravate"),
    RESOLVE_CONFLICT("resolve.conflict"),
    RESOLVE_REQUIRES("resolve.requires"),
    RESOLVE_UNKNOWN_OVERRIDE("resolve.unknown-override"),
    RESOLVE_INSTANT_NO_DURATION("resolve.instant-no-duration"),
    RESOLVE_INVALID_DURATION("resolve.invalid-duration"),
    RESOLVE_MEASURE_NEEDS_DURATION("resolve.measure-needs-duration"),
    RESOLVE_WEAVE_FORMAT("resolve.weave-format"),
    RESOLVE_WEAVE_POSITIVE("resolve.weave-positive"),
    /** Backdate reaches beyond the limitation period of the primary rule. Placeholders: {@code rule}, {@code duration}. */
    RESOLVE_LIMITATION("resolve.limitation"),
    /** An explicit duration lies outside the layout guideline and no ground is stated. Placeholders: {@code duration}, {@code layout}. */
    RESOLVE_DEPARTURE_UNJUSTIFIED("resolve.departure-unjustified"),
    /** A term can be appended only for a temporal measure. Placeholders: {@code measure}. */
    RESOLVE_CONSECUTIVE_TEMPORAL("resolve.consecutive-temporal"),
    /** Evidence is demanded by an annotation and none is stated or on file. Placeholders: none. */
    RESOLVE_EVIDENCE_REQUIRED("resolve.evidence-required"),
    /** Evidence is demanded by the standard of the measure and none is stated. Placeholders: {@code measure}. */
    RESOLVE_EVIDENCE_STANDARD("resolve.evidence-standard"),

    /** Suspended-sentence header. Placeholders: none. */
    SANCTION_SUSPENDED("sanction.suspended"),
    /** Header of a sanction recorded awaiting a second signature. Placeholders: none. */
    SANCTION_UNSIGNED("sanction.unsigned"),
    /** Line stating that a second signature is demanded. Placeholders: none. */
    LINE_COSIGN("sanction.line.cosign"),
    /** Suspended-sentences-activated line. Placeholders: {@code count}. */
    LINE_SUSPENDED_ACTIVATED("sanction.line.suspended-activated"),
    /** Sanction-review-due notification. Placeholders: {@code id}, {@code measure}, {@code staff}. */
    NOTIFY_REVIEW("notify.review"),
    /** A sanction awaits a second signature. Placeholders: {@code id}, {@code measure}, {@code target}, {@code staff}. */
    NOTIFY_COSIGN_DUE("notify.cosign-due"),
    /** A sanction received its second signature. Placeholders: {@code id}, {@code measure}, {@code target}, {@code issuer}, {@code staff}. */
    NOTIFY_COSIGN("notify.cosign"),
    /** A sanction was vacated for want of a second signature. Placeholders: {@code id}, {@code measure}, {@code staff}. */
    NOTIFY_COSIGN_LAPSED("notify.cosign-lapsed"),
    /** Suspend/stay exclusivity diagnostic. Placeholders: none. */
    RESOLVE_SUSPEND_STAY("resolve.suspend-stay"),

    /** Enforce command usage. Placeholders: {@code measures}, {@code layouts}. */
    ENFORCE_HELP("enforce.help"),

    /** Applied-sanction header. Placeholders: none. */
    SANCTION_APPLIED("sanction.applied"),
    /** Stayed-sanction header. Placeholders: none. */
    SANCTION_STAYED("sanction.stayed"),
    /** Dry-run header. Placeholders: none. */
    SANCTION_DRY_RUN("sanction.dry-run"),
    /** Dry-run footer. Placeholders: none. */
    SANCTION_DRY_RUN_FOOTER("sanction.dry-run-footer"),

    /** Notice shown when a muted player attempts to speak or use a blocked command. Placeholders: none. */
    BEHAVIOUR_MUTED("behaviour.muted"),
    /** Notice shown when a player is confined to quarantine. Placeholders: none. */
    BEHAVIOUR_QUARANTINE_APPLIED("behaviour.quarantine.applied"),
    /** Notice shown when a quarantined player reaches the confinement boundary. Placeholders: none. */
    BEHAVIOUR_QUARANTINE_BOUNDARY("behaviour.quarantine.boundary"),

    /** Target line. Placeholders: {@code target}. */
    LINE_TARGET("sanction.line.target"),
    /** Measure line. Placeholders: {@code measure}. */
    LINE_MEASURE("sanction.line.measure"),
    /** Layout line. Placeholders: {@code layout}. */
    LINE_LAYOUT("sanction.line.layout"),
    /** Rule line. Placeholders: {@code rule}. */
    LINE_RULE("sanction.line.rule"),
    /** Reason line. Placeholders: {@code reason}. */
    LINE_REASON("sanction.line.reason"),
    /** Duration line. Placeholders: {@code duration}. */
    LINE_DURATION("sanction.line.duration"),
    /** Escalated-duration line. Placeholders: {@code duration}, {@code prior}. */
    LINE_DURATION_ESCALATED("sanction.line.duration-escalated"),
    /** Stay line. Placeholders: {@code duration}. */
    LINE_STAY("sanction.line.stay"),
    /** Flags line. Placeholders: {@code flags}. */
    LINE_FLAGS("sanction.line.flags"),
    /** Identifier line. Placeholders: {@code id}. */
    LINE_ID("sanction.line.id"),
    /** Stays-activated line. Placeholders: {@code count}. */
    LINE_STAYS_ACTIVATED("sanction.line.stays-activated"),
    /** Moment at which a term appended to another begins to run. Placeholders: {@code when}. */
    LINE_TERM_START("sanction.line.term-start"),

    /** Warning delivered to the target. Placeholders: {@code reason}. */
    MECHANISM_WARN("mechanism.warn"),
    /** Kick screen for punitive kicks. Placeholders: {@code reason}. */
    MECHANISM_KICK("mechanism.kick"),
    /** Notice to the subject of a behavioural sanction. Placeholders: {@code measure}, {@code duration}, {@code reason}, {@code id}. */
    MECHANISM_NOTICE("mechanism.notice"),
    /** How a connected subject contests a sanction. Placeholders: {@code id}. */
    MECHANISM_APPEAL_HINT("mechanism.appeal-hint"),

    /** Connection-refusal screen. Placeholders: {@code reason}, {@code measure}, {@code id}. */
    ACCESS_BANNED("access.banned"),
    /** Line appended to the refusal screen of a sanction that may be contested. Placeholders: {@code id}. */
    ACCESS_APPEAL_HINT("access.appeal-hint"),

    /** Formal-warning header shown when a warn-first gate downgrades an offence. Placeholders: none. */
    SANCTION_WARNING("sanction.warning"),
    /** Warning-progress line. Placeholders: {@code count}, {@code required}. */
    LINE_WARNING("sanction.line.warning"),
    /** Notification summary. Placeholders: {@code staff}, {@code measure}, {@code target}, {@code rule}, {@code duration}, {@code reason}. */
    NOTIFY_SUMMARY("notify.summary"),

    /** Compact one-line executor report. Placeholders: {@code target}, {@code measure}, {@code duration}, {@code reason}. */
    SANCTION_COMPACT("sanction.compact"),
    /** Public sanction broadcast. Placeholders: {@code target}, {@code staff}, {@code measure}, {@code duration}, {@code reason}. */
    BROADCAST_SANCTION("broadcast.sanction"),
    /** Inline reason display. Placeholders: {@code short}. */
    REASON_DISPLAY("reason.display"),
    /** Reason hover card. Placeholders: {@code reason}, {@code measure}, {@code rule}, {@code duration}, {@code staff}, {@code when}. */
    REASON_CARD("reason.card"),
    /** Verbose-reports-enabled notice. Placeholders: none. */
    PREF_VERBOSE_ON("pref.verbose-on"),
    /** Verbose-reports-disabled notice. Placeholders: none. */
    PREF_VERBOSE_OFF("pref.verbose-off"),
    /** Console-verbose notice. Placeholders: none. */
    PREF_CONSOLE("pref.console"),
    /** Display name of the vacate lift kind. Placeholders: none. */
    LIFT_KIND_VACATE("lift.kind.vacate"),
    /** Display name of the pardon lift kind. Placeholders: none. */
    LIFT_KIND_PARDON("lift.kind.pardon"),
    /** Display name of the time-served lift kind. Placeholders: none. */
    LIFT_KIND_TIME_SERVED("lift.kind.time-served"),
    /** Lift confirmation to the actor. Placeholders: {@code id}, {@code target}, {@code measure}, {@code actor}. */
    LIFT_SUCCESS("lift.success"),
    /** Sanction-not-found notice. Placeholders: {@code id}. */
    LIFT_NOT_FOUND("lift.not-found"),
    /** Already-lifted notice. Placeholders: {@code id}. */
    LIFT_ALREADY("lift.already"),
    /** Public lift announcement. Placeholders: {@code target}, {@code staff}, {@code measure}. */
    LIFT_BROADCAST("lift.broadcast"),
    /** Notice to a player whose sanction was lifted. Placeholders: none. */
    BEHAVIOUR_LIFTED("behaviour.lifted"),
    /** Sanction-info header. Placeholders: {@code id}. */
    INFO_HEADER("info.header"),
    /** Sanction-info status line. Placeholders: {@code status}. */
    INFO_STATUS("info.status"),
    /** Sanction-info staff line. Placeholders: {@code staff}. */
    INFO_STAFF("info.staff"),
    /** Sanction-info second-signature line. Placeholders: {@code actor}. */
    INFO_COSIGN("info.cosign"),
    /** Docket header. Placeholders: {@code player}, {@code total}, {@code page}, {@code pages}. */
    DOCKET_HEADER("docket.header"),
    /** Docket empty notice. Placeholders: none. */
    DOCKET_EMPTY("docket.empty"),
    /** Docket entry line. Placeholders: {@code id}, {@code measure}, {@code rule}, {@code status}, {@code reason}. */
    DOCKET_ENTRY("docket.entry"),
    /** Unknown-player notice. Placeholders: {@code player}. */
    DOCKET_UNKNOWN("docket.unknown"),
    /** Reload result. Placeholders: {@code ok}, {@code failed}. */
    RELOAD_DONE("reload.done"),
    /** Retention pruning is disabled. Placeholders: none. */
    PRUNE_DISABLED("prune.disabled"),
    /** Configured retention horizons. Placeholders: {@code signals}, {@code transcripts}, {@code sessions}, {@code audit}, {@code firings}, {@code addresses}. */
    PRUNE_PREVIEW("prune.preview"),
    /** Prune result. Placeholders: {@code total}, {@code signals}, {@code transcripts}, {@code sessions}, {@code audit}, {@code firings}, {@code addresses}. */
    PRUNE_DONE("prune.done"),
    /** Amend confirmation. Placeholders: {@code id}, {@code diff}. */
    SANCTION_AMENDED("sanction.amended"),
    /** Changed-field fragment: primary rule. Placeholders: {@code from}, {@code to}. */
    REVISION_RULE("sanction.revision.rule"),
    /** Changed-field fragment: reason. Placeholders: none. */
    REVISION_REASON("sanction.revision.reason"),
    /** Changed-field fragment: expiry. Placeholders: {@code from}, {@code to}. */
    REVISION_EXPIRY("sanction.revision.expiry"),
    /** Expiry value of a sanction that never expires. Placeholders: none. */
    REVISION_NO_EXPIRY("sanction.revision.no-expiry"),
    /** Changed-field fragment: cited provisions. Placeholders: {@code count}. */
    REVISION_PROVISIONS("sanction.revision.provisions"),
    /** Changed-field fragment: a provisional hold was confirmed. Placeholders: none. */
    REVISION_CONFIRMED("sanction.revision.confirmed"),
    /** Changed-field fragment: time already spent under the sanction, counted toward the new term. Placeholders: {@code duration}. */
    REVISION_CREDITED("sanction.revision.credited"),
    /** Shown in place of the fragments when nothing changed. Placeholders: none. */
    REVISION_NONE("sanction.revision.none"),
    /** Text placed between two changed-field fragments. Placeholders: none. */
    REVISION_SEPARATOR("sanction.revision.separator"),
    /** Docket woven-under line. Placeholders: {@code parent}. */
    DOCKET_WOVEN("docket.woven"),

    /** Appeal must be submitted by a player. Placeholders: none. */
    APPEAL_PLAYER_ONLY("appeal.player-only"),
    /** Appeal targets another player's sanction. Placeholders: none. */
    APPEAL_NOT_YOURS("appeal.not-yours"),
    /** Sanction is not appealable. Placeholders: none. */
    APPEAL_NOT_APPEALABLE("appeal.not-appealable"),
    /** Sanction already lifted. Placeholders: none. */
    APPEAL_ALREADY_LIFTED("appeal.already-lifted"),
    /** A pending appeal already exists. Placeholders: {@code id}. */
    APPEAL_DUPLICATE("appeal.duplicate"),
    /** Appeal submitted. Placeholders: {@code id}, {@code appeal}. */
    APPEAL_SUBMITTED("appeal.submitted"),
    /** Appeal not found. Placeholders: {@code id}. */
    APPEAL_NOT_FOUND("appeal.not-found"),
    /** Appeal already decided. Placeholders: {@code id}. */
    APPEAL_ALREADY_DECIDED("appeal.already-decided"),
    /** Appeal accepted. Placeholders: {@code id}. */
    APPEAL_ACCEPTED("appeal.accepted"),
    /** Appeal denied. Placeholders: {@code id}. */
    APPEAL_DENIED("appeal.denied"),
    /** Reviewer issued the appealed sanction and may not decide the appeal. Placeholders: {@code id}. */
    APPEAL_RECUSED("appeal.recused"),
    /** Reviewer decided an earlier appeal against the same sanction. Placeholders: {@code id}. */
    APPEAL_RECUSED_REVIEWER("appeal.recused-reviewer"),
    /** Reviewer is the appellant or the subject of the appealed sanction. Placeholders: {@code id}. */
    APPEAL_RECUSED_SUBJECT("appeal.recused-subject"),
    /** Reviewer entered the case as a party. Placeholders: {@code id}. */
    APPEAL_RECUSED_PARTY("appeal.recused-party"),
    /** The sanction is an unconfirmed provisional hold and the claim is not about authority. Placeholders: {@code id}. */
    APPEAL_PROVISIONAL("appeal.provisional"),
    /** A denial over an unconfirmed provisional hold cannot be declared final. Placeholders: {@code id}. */
    APPEAL_FINAL_PROVISIONAL("appeal.final-provisional"),
    /** The filer entered a pending case. Placeholders: {@code id}, {@code appeal}. */
    APPEAL_JOINED("appeal.joined"),
    /** The filer is already a party of the pending case. Placeholders: {@code appeal}. */
    APPEAL_PARTY_ALREADY("appeal.party-already"),
    /** Ground fragment: the substance of the decision. Placeholders: none. */
    APPEAL_GROUND_MERITS("appeal.ground.merits"),
    /** Ground fragment: the authority behind the decision. Placeholders: none. */
    APPEAL_GROUND_ULTRA_VIRES("appeal.ground.ultra-vires"),
    /** The sanction admits no further appeal in this round. Placeholders: {@code id}. */
    APPEAL_EXHAUSTED("appeal.exhausted"),
    /** The interval after a denial has not passed. Placeholders: {@code id}, {@code duration}. */
    APPEAL_TOO_SOON("appeal.too-soon"),
    /** The denial closed the sanction to further appeal. Placeholders: {@code id}. */
    APPEAL_FINAL("appeal.final"),
    /** The sanction is open to appeal again. Placeholders: {@code id}. */
    APPEAL_REOPENED("appeal.reopened"),
    /** Pending appeals header. Placeholders: {@code total}, {@code page}, {@code pages}. */
    APPEALS_HEADER("appeals.header"),
    /** No pending appeals. Placeholders: none. */
    APPEALS_EMPTY("appeals.empty"),
    /** Pending appeal entry. Placeholders: {@code appeal}, {@code id}, {@code appellant}, {@code text}. */
    APPEALS_ENTRY("appeals.entry"),
    /** New-appeal notification. Placeholders: {@code player}, {@code id}, {@code appeal}, {@code text}. */
    NOTIFY_APPEAL("notify.appeal"),
    /** Appeal verdict fragment: accepted. Placeholders: none. */
    APPEAL_STATUS_ACCEPTED("appeal.status.accepted"),
    /** Appeal verdict fragment: denied. Placeholders: none. */
    APPEAL_STATUS_DENIED("appeal.status.denied"),
    /** Appeal verdict delivered to the appellant. Placeholders: {@code appeal}, {@code verdict}, {@code reason}. */
    APPEAL_DECIDED_SUBJECT("appeal.decided-subject"),
    /** Appeal decision notification. Placeholders: {@code appeal}, {@code id}, {@code verdict}, {@code reviewer}. */
    NOTIFY_APPEAL_DECISION("notify.appeal-decision"),
    /** Reinstatement notification. Placeholders: {@code staff}, {@code id}, {@code target}. */
    NOTIFY_UNLIFT("notify.unlift"),
    /** Bulk-lift notification. Placeholders: {@code staff}, {@code count}, {@code value}. */
    NOTIFY_BULK_LIFT("notify.bulk-lift"),
    /** Automaton firing notification. Placeholders: {@code automaton}, {@code rule}, {@code event}, {@code subject}. */
    NOTIFY_DISPATCH("notify.dispatch"),
    /** An armed automaton matched a staff member and applied nothing. Placeholders: {@code automaton}, {@code rule}, {@code event}, {@code subject}. */
    NOTIFY_IMMUNE("notify.immune"),
    /** A staff member opened or entered a case. Placeholders: {@code staff}, {@code id}, {@code appeal}, {@code ground}, {@code text}. */
    NOTIFY_CONTEST("notify.contest"),

    /** Evasion alert broadcast. Placeholders: {@code name}, {@code score}, {@code banned}. */
    FINGERPRINT_ALERT("fingerprint.alert"),
    /** Fingerprint inspection header. Placeholders: {@code name}. */
    FINGERPRINT_HEADER("fingerprint.header"),
    /** No-session notice. Placeholders: none. */
    FINGERPRINT_NO_SESSION("fingerprint.no-session"),
    /** Signal line. Placeholders: {@code label}, {@code value}. */
    FINGERPRINT_LINE("fingerprint.line"),
    /** No-match notice. Placeholders: none. */
    FINGERPRINT_NO_MATCH("fingerprint.no-match"),
    /** Match notice. Placeholders: {@code banned}, {@code score}, {@code signals}. */
    FINGERPRINT_MATCH("fingerprint.match"),
    /** Target-offline notice. Placeholders: {@code name}. */
    FINGERPRINT_NOT_ONLINE("fingerprint.not-online"),
    /** Name resolves to no known account. Placeholders: {@code name}. */
    FINGERPRINT_UNKNOWN_ACCOUNT("fingerprint.unknown-account"),
    /** No evasion alert retained for the account. Placeholders: {@code name}. */
    FINGERPRINT_NO_ALERT("fingerprint.no-alert"),
    /** Alert adjudicated. Placeholders: {@code name}, {@code verdict}. */
    FINGERPRINT_ADJUDICATED("fingerprint.adjudicated"),
    /** Verdict fragment: confirmed match. Placeholders: none. */
    FINGERPRINT_VERDICT_MATCH("fingerprint.verdict.match"),
    /** Verdict fragment: distinct persons. Placeholders: none. */
    FINGERPRINT_VERDICT_DISTINCT("fingerprint.verdict.distinct"),
    /** Distinct-person record added. Placeholders: {@code first}, {@code second}. */
    FINGERPRINT_EXEMPTED("fingerprint.exempted"),
    /** Distinct-person record removed. Placeholders: {@code first}, {@code second}. */
    FINGERPRINT_UNEXEMPTED("fingerprint.unexempted"),
    /** No distinct-person record exists. Placeholders: {@code first}, {@code second}. */
    FINGERPRINT_NOT_EXEMPT("fingerprint.not-exempt"),
    /** An account cannot be exempted against itself. Placeholders: none. */
    FINGERPRINT_EXEMPT_SELF("fingerprint.exempt-self"),

    /** Storage probe start. Placeholders: none. */
    DIAG_PING_PROBING("diag.ping.probing"),
    /** Storage probe success. Placeholders: {@code latency}, {@code schema}. */
    DIAG_PING_OK("diag.ping.ok"),
    /** Storage probe failure. Placeholders: none. */
    DIAG_PING_UNAVAILABLE("diag.ping.unavailable"),

    /** Rule count. Placeholders: {@code count}. */
    DIAG_RULES_COUNT("diag.rules.count"),
    /** Single rule. Placeholders: {@code id}, {@code description}. */
    DIAG_RULES_ENTRY("diag.rules.entry"),
    /** Unknown rule. Placeholders: {@code id}. */
    DIAG_RULES_UNDEFINED("diag.rules.undefined"),

    /** Layout list. Placeholders: {@code count}, {@code keys}. */
    DIAG_LAYOUTS_LIST("diag.layouts.list"),
    /** Unknown layout. Placeholders: {@code key}. */
    DIAG_LAYOUTS_UNKNOWN("diag.layouts.unknown"),
    /** Layout header. Placeholders: {@code key}. */
    DIAG_LAYOUT_HEADER("diag.layout.header"),
    /** Layout measure line. Placeholders: {@code measure}. */
    DIAG_LAYOUT_MEASURE("diag.layout.measure"),
    /** Layout rule line. Placeholders: {@code rule}, {@code description}. */
    DIAG_LAYOUT_RULE("diag.layout.rule"),
    /** Layout reason line. Placeholders: {@code reason}. */
    DIAG_LAYOUT_REASON("diag.layout.reason"),
    /** Layout duration line. Placeholders: {@code duration}. */
    DIAG_LAYOUT_DURATION("diag.layout.duration"),
    /** Layout escalation line. Placeholders: {@code ladder}. */
    DIAG_LAYOUT_ESCALATION("diag.layout.escalation"),
    /** Layout flags line. Placeholders: {@code flags}. */
    DIAG_LAYOUT_FLAGS("diag.layout.flags"),

    /** Annotation list. Placeholders: {@code count}, {@code names}. */
    DIAG_ANNOTATIONS_LIST("diag.annotations.list"),
    /** Unknown annotation. Placeholders: {@code name}. */
    DIAG_ANNOTATION_UNKNOWN("diag.annotation.unknown"),
    /** Annotation header. Placeholders: {@code name}. */
    DIAG_ANNOTATION_HEADER("diag.annotation.header"),
    /** Annotation scope line. Placeholders: {@code scope}. */
    DIAG_ANNOTATION_SCOPE("diag.annotation.scope"),
    /** Annotation permission line. Placeholders: {@code permission}. */
    DIAG_ANNOTATION_PERMISSION("diag.annotation.permission"),
    /** Annotation implies line. Placeholders: {@code names}. */
    DIAG_ANNOTATION_IMPLIES("diag.annotation.implies"),
    /** Annotation requires line. Placeholders: {@code names}. */
    DIAG_ANNOTATION_REQUIRES("diag.annotation.requires"),
    /** Annotation conflicts line. Placeholders: {@code names}. */
    DIAG_ANNOTATION_CONFLICTS("diag.annotation.conflicts"),
    /** Automaton list header. Placeholders: {@code count}. */
    ALAM_LIST_HEADER("alam.list.header"),
    /** Automaton list entry. Placeholders: {@code automaton}, {@code rule}, {@code event}, {@code stages}. */
    ALAM_LIST_ENTRY("alam.list.entry"),
    /** Automaton list entry for an open breaker. Placeholders: {@code automaton}, {@code rule}, {@code event}, {@code stages}. */
    ALAM_LIST_ENTRY_TRIPPED("alam.list.entry-tripped"),
    /** Breaker rearmed. Placeholders: {@code automaton}. */
    ALAM_REARM_DONE("alam.rearm.done"),
    /** Breaker was already closed. Placeholders: {@code automaton}. */
    ALAM_REARM_NOT_TRIPPED("alam.rearm.not-tripped"),
    /** Every breaker rearmed. Placeholders: {@code count}. */
    ALAM_REARM_ALL("alam.rearm.all"),
    /** Simulation header. Placeholders: {@code kind}, {@code subject}. */
    ALAM_SIM_HEADER("alam.sim.header"),
    /** Simulated firing. Placeholders: {@code automaton}, {@code rule}. */
    ALAM_SIM_FIRE("alam.sim.fire"),
    /** Simulated skip. Placeholders: {@code automaton}, {@code rule}, {@code decision}. */
    ALAM_SIM_SKIP("alam.sim.skip"),
    /** No rule fired in simulation. Placeholders: none. */
    ALAM_SIM_EMPTY("alam.sim.empty"),
    /** Unknown event kind. Placeholders: {@code kind}. */
    ALAM_SIM_UNKNOWN_KIND("alam.sim.unknown-kind"),
    /** Definition source planned without error. Placeholders: {@code file}, {@code errors}, {@code warnings}. */
    ALAM_VALIDATE_OK("alam.validate.ok"),
    /** Definition source rejected. Placeholders: {@code file}, {@code errors}, {@code warnings}. */
    ALAM_VALIDATE_FAIL("alam.validate.fail"),
    /** One compiler diagnostic. Placeholders: {@code code}, {@code line}, {@code column}, {@code message}. */
    ALAM_VALIDATE_LINE("alam.validate.line"),
    /** Source line of a diagnostic with the offending column marked. Placeholders: {@code source}. */
    ALAM_VALIDATE_SOURCE("alam.validate.source"),
    /** Path does not name a readable definition source. Placeholders: {@code file}. */
    ALAM_VALIDATE_UNREADABLE("alam.validate.unreadable"),
    /** Automaton armed at runtime. Placeholders: {@code automaton}. */
    ALAM_ARM_DONE("alam.arm.done"),
    /** No automaton of that name is loaded. Placeholders: {@code automaton}. */
    ALAM_ARM_UNKNOWN("alam.arm.unknown"),
    /** Automaton returned to dry-run at runtime. Placeholders: {@code automaton}. */
    ALAM_DISARM_DONE("alam.disarm.done"),
    /** Simulated firing rejected below the standard of proof. Placeholders: {@code measure}, {@code score}, {@code required}. */
    ALAM_SIM_STANDARD("alam.sim.standard"),
    /** The target of a simulated firing is immune: a live firing would be held to dry-run. Placeholders: none. */
    ALAM_SIM_IMMUNE("alam.sim.immune"),

    /** Panel tree node labels, one per technical path segment. Placeholders: none. */
    HIVE_NODE_PLAYERS("hive.node.players"),
    HIVE_NODE_SANCTIONS("hive.node.sanctions"),
    HIVE_NODE_LIFTS("hive.node.lifts"),
    HIVE_NODE_JOINDERS("hive.node.joinders"),
    HIVE_NODE_PROVISIONS("hive.node.provisions"),
    HIVE_NODE_SIGNALS("hive.node.signals"),
    HIVE_NODE_TRANSCRIPT("hive.node.transcript"),
    HIVE_NODE_RATIONALE("hive.node.rationale"),
    HIVE_NODE_AMENDS("hive.node.amends"),
    HIVE_NODE_WEAVES("hive.node.weaves"),
    HIVE_NODE_TRAIL("hive.node.trail"),
    HIVE_NODE_APPEALS("hive.node.appeals"),
    HIVE_NODE_TRACEBACKS("hive.node.tracebacks"),
    HIVE_NODE_AUTOMATA("hive.node.automata"),
    HIVE_NODE_RULES("hive.node.rules"),
    HIVE_NODE_FIRINGS("hive.node.firings"),
    HIVE_NODE_BY_TYPE("hive.node.by-type"),
    HIVE_NODE_CLUSTERS("hive.node.clusters"),
    HIVE_NODE_SUSPECTS("hive.node.suspects"),
    HIVE_NODE_ACCOUNTS("hive.node.accounts"),
    HIVE_NODE_MEMBERS("hive.node.members"),
    HIVE_NODE_COINCIDENT("hive.node.coincident"),
    HIVE_NODE_EVIDENCE("hive.node.evidence"),
    HIVE_NODE_REVISIONS("hive.node.revisions"),

    /** Panel value labels, one per technical value name. Placeholders: none. */
    HIVE_VALUE_SUBJECTS("hive.value.subjects"),
    HIVE_VALUE_NAME("hive.value.name"),
    HIVE_VALUE_UUID("hive.value.uuid"),
    HIVE_VALUE_TOTAL("hive.value.total"),
    HIVE_VALUE_COUNT("hive.value.count"),
    HIVE_VALUE_ID("hive.value.id"),
    HIVE_VALUE_MEASURE("hive.value.measure"),
    HIVE_VALUE_RULE("hive.value.rule"),
    HIVE_VALUE_REASON("hive.value.reason"),
    HIVE_VALUE_STATUS("hive.value.status"),
    HIVE_VALUE_ISSUED("hive.value.issued"),
    HIVE_VALUE_EXPIRES("hive.value.expires"),
    HIVE_VALUE_BEHAVIOUR("hive.value.behaviour"),
    HIVE_VALUE_APPEALABLE("hive.value.appealable"),
    HIVE_VALUE_ORIGIN("hive.value.origin"),
    HIVE_VALUE_STAFF("hive.value.staff"),
    HIVE_VALUE_PARENT("hive.value.parent"),
    HIVE_VALUE_LIFTED_AT("hive.value.lifted-at"),
    HIVE_VALUE_LIFTED_BY("hive.value.lifted-by"),
    HIVE_VALUE_LIFT_KIND("hive.value.lift-kind"),
    HIVE_VALUE_TEXT("hive.value.text"),
    HIVE_VALUE_TYPE("hive.value.type"),
    HIVE_VALUE_VALUE("hive.value.value"),
    HIVE_VALUE_WEIGHT("hive.value.weight"),
    HIVE_VALUE_ENTRIES("hive.value.entries"),
    HIVE_VALUE_APPELLANTS("hive.value.appellants"),
    HIVE_VALUE_SANCTION("hive.value.sanction"),
    HIVE_VALUE_APPELLANT("hive.value.appellant"),
    HIVE_VALUE_VERDICT("hive.value.verdict"),
    HIVE_VALUE_REVIEWER("hive.value.reviewer"),
    HIVE_VALUE_CREATED("hive.value.created"),
    HIVE_VALUE_SANCTIONS("hive.value.sanctions"),
    HIVE_VALUE_REVISIONS("hive.value.revisions"),
    HIVE_VALUE_SCHEMA("hive.value.schema"),
    HIVE_VALUE_UPTIME("hive.value.uptime"),
    HIVE_VALUE_SANCTIONS_TOTAL("hive.value.sanctions-total"),
    HIVE_VALUE_SANCTIONS_ACTIVE("hive.value.sanctions-active"),
    HIVE_VALUE_APPEALS_PENDING("hive.value.appeals-pending"),
    HIVE_VALUE_RULES("hive.value.rules"),
    HIVE_VALUE_BOUND_RULES("hive.value.bound-rules"),
    HIVE_VALUE_AUTOMATA("hive.value.automata"),
    HIVE_VALUE_RECORDED("hive.value.recorded"),
    HIVE_VALUE_LIVE("hive.value.live"),
    HIVE_VALUE_BREAKER("hive.value.breaker"),
    HIVE_VALUE_FIRED_ISSUED("hive.value.fired-issued"),
    HIVE_VALUE_FIRED_TRIAL("hive.value.fired-trial"),
    HIVE_VALUE_FIRED_REJECTED("hive.value.fired-rejected"),
    HIVE_VALUE_LAST_FIRED("hive.value.last-fired"),
    HIVE_VALUE_AUTOMATON("hive.value.automaton"),
    HIVE_VALUE_EVENTS("hive.value.events"),
    HIVE_VALUE_TRIGGER("hive.value.trigger"),
    HIVE_VALUE_STAGES("hive.value.stages"),
    HIVE_VALUE_EVENT("hive.value.event"),
    HIVE_VALUE_DECISION("hive.value.decision"),
    HIVE_VALUE_TRIAL("hive.value.trial"),
    HIVE_VALUE_TIME("hive.value.time"),
    HIVE_VALUE_SUBJECT("hive.value.subject"),
    HIVE_VALUE_LINES("hive.value.lines"),
    HIVE_VALUE_CONTENTS("hive.value.contents"),
    HIVE_VALUE_PRIOR_SANCTIONS("hive.value.prior-sanctions"),
    HIVE_VALUE_PRIOR_WARNINGS("hive.value.prior-warnings"),
    HIVE_VALUE_IN_PROBATION("hive.value.in-probation"),
    HIVE_VALUE_ESCALATED("hive.value.escalated"),
    HIVE_VALUE_LADDER_INDEX("hive.value.ladder-index"),
    HIVE_VALUE_BASE_DURATION("hive.value.base-duration"),
    HIVE_VALUE_FINAL_DURATION("hive.value.final-duration"),
    HIVE_VALUE_DOWNGRADED("hive.value.downgraded"),
    HIVE_VALUE_VALUES("hive.value.values"),
    HIVE_VALUE_ACCOUNTS("hive.value.accounts"),
    HIVE_VALUE_CASE("hive.value.case"),
    HIVE_VALUE_CLUSTERS("hive.value.clusters"),
    HIVE_VALUE_SIZE("hive.value.size"),
    HIVE_VALUE_REPRESENTATIVE("hive.value.representative"),
    HIVE_VALUE_REP_CASE("hive.value.rep-case"),
    HIVE_VALUE_MEMBERS("hive.value.members"),
    HIVE_VALUE_CLUSTER_SIZE("hive.value.cluster-size"),
    HIVE_VALUE_ONLINE("hive.value.online"),
    HIVE_VALUE_COINCIDENT("hive.value.coincident"),
    HIVE_VALUE_EVASION_SCORE("hive.value.evasion-score"),
    HIVE_VALUE_MATCHED("hive.value.matched"),
    HIVE_VALUE_PROBABILITY("hive.value.probability"),
    HIVE_VALUE_TOTAL_BITS("hive.value.total-bits"),
    HIVE_VALUE_PRIOR_BITS("hive.value.prior-bits"),
    HIVE_VALUE_ACTION("hive.value.action"),
    HIVE_VALUE_ACTOR("hive.value.actor"),
    HIVE_VALUE_DETAIL("hive.value.detail"),
    HIVE_VALUE_TERM_START("hive.value.term-start"),
    HIVE_VALUE_DEPARTURE("hive.value.departure"),
    HIVE_VALUE_CREDITED("hive.value.credited"),
    HIVE_VALUE_URL("hive.value.url"),
    HIVE_VALUE_ADDED_BY("hive.value.added-by"),
    HIVE_VALUE_COSIGN_BY("hive.value.cosign-by"),
    HIVE_VALUE_COSIGN_UNTIL("hive.value.cosign-until"),
    HIVE_VALUE_REMOVED_AT("hive.value.removed-at"),
    HIVE_VALUE_REMOVED_BY("hive.value.removed-by"),
    HIVE_VALUE_PROVISIONAL("hive.value.provisional"),
    HIVE_VALUE_IN_FORCE("hive.value.in-force"),
    HIVE_VALUE_GROUND("hive.value.ground"),
    HIVE_VALUE_CONTESTED("hive.value.contested"),

    /** Panel fragment: who performed an action. Placeholders: {@code actor}. */
    HIVE_TEXT_BY("hive.text.by"),
    /** Panel fragment: the case a sanction is joined under. Placeholders: {@code parent}. */
    HIVE_TEXT_UNDER("hive.text.under"),
    /** Panel fragment: the event a rule observes. Placeholders: {@code event}. */
    HIVE_TEXT_ON_EVENT("hive.text.on-event"),
    /** Panel mark of an automaton whose breaker is open. Placeholders: none. */
    HIVE_TEXT_TRIPPED("hive.text.tripped"),
    /** Panel mark of an automaton that applies no effect. Placeholders: none. */
    HIVE_TEXT_TRIAL("hive.text.trial"),
    /** Panel mark of an evidence record that was removed. Placeholders: none. */
    HIVE_TEXT_REMOVED("hive.text.removed"),
    /** Panel rendering of a set flag. Placeholders: none. */
    HIVE_TEXT_SET("hive.text.set"),
    /** Panel rendering of an unset flag. Placeholders: none. */
    HIVE_TEXT_UNSET("hive.text.unset"),
    /** Panel rendering of a moment that does not come. Placeholders: none. */
    HIVE_TEXT_NEVER("hive.text.never"),
    /** Panel origin of a sanction issued without a layout. Placeholders: none. */
    HIVE_TEXT_MANUAL("hive.text.manual"),
    /** Panel status of an undecided submission. Placeholders: none. */
    HIVE_TEXT_PENDING("hive.text.pending"),
    /** Panel outcome of a firing that produced a sanction. Placeholders: none. */
    HIVE_TEXT_ISSUED("hive.text.issued"),
    /** Panel outcome of a firing evaluated without effect. Placeholders: none. */
    HIVE_TEXT_TRIAL_RUN("hive.text.trial-run"),
    /** Panel outcome of a rejected firing. Placeholders: none. */
    HIVE_TEXT_REJECTED("hive.text.rejected"),
    /** Panel status of a recorded decision trace. Placeholders: none. */
    HIVE_TEXT_RECORDED("hive.text.recorded"),
    /** Panel status of an absent decision trace. Placeholders: none. */
    HIVE_TEXT_UNRECORDED("hive.text.unrecorded"),
    /** Panel state of a closed breaker. Placeholders: none. */
    HIVE_TEXT_CLOSED("hive.text.closed"),
    /** Panel state of a breaker held open until an explicit rearm. Placeholders: none. */
    HIVE_TEXT_HELD("hive.text.held"),
    /** Panel state of a breaker open until its cooldown lapses. Placeholders: {@code when}. */
    HIVE_TEXT_OPEN_UNTIL("hive.text.open-until"),
    /** Panel relative time in the past. Placeholders: {@code span}. */
    HIVE_TEXT_AGO("hive.text.ago"),
    /** Panel relative time in the future. Placeholders: {@code span}. */
    HIVE_TEXT_AHEAD("hive.text.ahead"),
    /** Panel relative time within the current second. Placeholders: none. */
    HIVE_TEXT_NOW("hive.text.now"),
    /** Panel rendering of an atomic trigger. Placeholders: none. */
    HIVE_TEXT_ATOMIC("hive.text.atomic"),
    /** Panel rendering of a rate-limited trigger. Placeholders: {@code span}. */
    HIVE_TEXT_COOLED("hive.text.cooled"),
    /** Panel rendering of a recurrence trigger. Placeholders: {@code count}, {@code span}, {@code part}. */
    HIVE_TEXT_REPEATED("hive.text.repeated"),
    /** Panel rendering of a sequence trigger. Placeholders: {@code count}, {@code span}, {@code part}. */
    HIVE_TEXT_SEQUENCE("hive.text.sequence"),
    /** Panel partition fragment: by subject. Placeholders: none. */
    HIVE_TEXT_PER_SUBJECT("hive.text.per-subject"),
    /** Panel partition fragment: one partition for the server. Placeholders: none. */
    HIVE_TEXT_PER_SERVER("hive.text.per-server"),
    /** Panel partition fragment: by an event field. Placeholders: {@code field}. */
    HIVE_TEXT_PER_FIELD("hive.text.per-field"),
    /** Panel control opening a transcript. Placeholders: {@code count}. */
    HIVE_TEXT_OPEN_LINES("hive.text.open-lines"),
    /** Panel link to the case tree of an account or sanction. Placeholders: none. */
    HIVE_TEXT_OPEN_CASE("hive.text.open-case"),
    /** Panel label of an account cluster. Placeholders: {@code name}, {@code count}. */
    HIVE_TEXT_CLUSTER("hive.text.cluster"),
    /** Panel label of the best evasion match. Placeholders: {@code name}, {@code count}. */
    HIVE_TEXT_MATCHED("hive.text.matched"),
    /** Panel status: no probe can be formed for the account. Placeholders: none. */
    HIVE_TEXT_NO_PROBE("hive.text.no-probe"),
    /** Panel status: the account holds no stored signal of a probed type. Placeholders: none. */
    HIVE_TEXT_NO_SIGNALS("hive.text.no-signals"),
    /** Panel rendering of one signal contribution. Placeholders: {@code mark}, {@code bits}, {@code u}, {@code decay}, {@code value}. */
    HIVE_TEXT_SIGNAL("hive.text.signal"),

    /** Client interface strings, served under their path without the {@code panel.} prefix. Placeholders in braces are substituted by the client: {@code values} and {@code subkeys} in the summary, {@code id} in the actions. */
    PANEL_NAV_BACK("panel.nav.back"),
    PANEL_NAV_FORWARD("panel.nav.forward"),
    PANEL_NAV_UP("panel.nav.up"),
    PANEL_NAV_REFRESH("panel.nav.refresh"),
    PANEL_SEARCH("panel.search"),
    PANEL_ISSUE_LABEL("panel.issue.label"),
    PANEL_ISSUE_HINT("panel.issue.hint"),
    PANEL_ISSUE_PROMPT("panel.issue.prompt"),
    PANEL_LOGIN_TOKEN("panel.login.token"),
    PANEL_LOGIN_ENTER("panel.login.enter"),
    PANEL_COLUMN_NAME("panel.column.name"),
    PANEL_COLUMN_TYPE("panel.column.type"),
    PANEL_COLUMN_DATA("panel.column.data"),
    PANEL_ROOT("panel.root"),
    PANEL_ABSENT("panel.absent"),
    PANEL_EMPTY("panel.empty"),
    PANEL_SUMMARY("panel.summary"),
    PANEL_ACTION_LIFT("panel.action.lift"),
    PANEL_ACTION_LIFTED("panel.action.lifted"),
    PANEL_ACTION_ACCEPT("panel.action.accept"),
    PANEL_ACTION_DENY("panel.action.deny"),
    PANEL_ACTION_REASON("panel.action.reason"),
    PANEL_CLOSE("panel.close"),
    PANEL_KIND_SANCTION("panel.kind.sanction"),
    PANEL_KIND_SUBJECT("panel.kind.subject"),
    PANEL_KIND_APPELLANT("panel.kind.appellant");

    private final String path;

    MessageKey(final String path) {
        this.path = path;
    }
    /**
     * Resolves the display key for a measure.
     *
     * @param measure the measure
     * @return the measure display key
     */
    public static MessageKey measureKey(final Measure measure) {
        return switch (measure) {
            case WARN -> MEASURE_WARN;
            case CENSURE -> MEASURE_CENSURE;
            case MUTE -> MEASURE_MUTE;
            case KICK -> MEASURE_KICK;
            case QUARANTINE -> MEASURE_QUARANTINE;
            case SUSPENSION -> MEASURE_SUSPENSION;
            case CUSTODY -> MEASURE_CUSTODY;
        };
    }

    /**
     * Resolves the display key for a persisted measure name.
     *
     * <p>Measure names reach display sites as raw strings read from storage; a name that matches no known measure (a value written by a future version, or a corrupted row) yields null, and the caller falls back to showing the raw name rather than failing the render.
     *
     * @param measureName the measure name, case-insensitive, possibly null
     * @return the measure display key, or null when the name is unrecognised
     */
    public static MessageKey measureKey(final String measureName) {
        if (measureName == null) {
            return null;
        }
        try {
            return measureKey(Measure.parse(measureName));
        } catch (final IllegalArgumentException unknown) {
            return null;
        }
    }

    /**
     * Resolves the display key for a lift kind.
     *
     * @param kind the lift kind
     * @return the kind display key
     */
    public static MessageKey liftKindKey(final org.synergyst.minutiae.execute.LiftKind kind) {
        return switch (kind) {
            case VACATE -> LIFT_KIND_VACATE;
            case PARDON -> LIFT_KIND_PARDON;
            case TIME_SERVED -> LIFT_KIND_TIME_SERVED;
        };
    }

    /**
     * Resolves the display key for an appeal ground.
     *
     * @param ground the ground
     * @return the ground display key
     */
    public static MessageKey groundKey(final org.synergyst.minutiae.storage.AppealGround ground) {
        return switch (ground) {
            case MERITS -> APPEAL_GROUND_MERITS;
            case ULTRA_VIRES -> APPEAL_GROUND_ULTRA_VIRES;
        };
    }

    /** Returns the dotted configuration path locating this message's template. */
    public String path() {
        return path;
    }
}