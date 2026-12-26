package org.synergyst.minutiae.storage.migration;

import java.util.List;

import static org.synergyst.minutiae.storage.migration.SchemaOp.AddColumn;
import static org.synergyst.minutiae.storage.migration.SchemaOp.Column;
import static org.synergyst.minutiae.storage.migration.SchemaOp.CreateIndex;
import static org.synergyst.minutiae.storage.migration.SchemaOp.CreateTable;
import static org.synergyst.minutiae.storage.migration.SchemaOp.Seed;

/**
 * Ordered registry of schema revisions.
 *
 * <p>The catalogue is append-only. Entries are never edited or removed once released; corrections are expressed as new higher-versioned revisions. The array is returned by reference for iteration; callers must not mutate it.
 *
 * <p>Timestamps are stored as epoch milliseconds throughout. A zero timestamp denotes the absence of the event it would record: no expiry, no decay, no scheduled review. Boolean state is stored as an integer restricted to zero and one.
 *
 * <h2>Column classes</h2>
 * <p>A column that participates in a key or an index, or that carries a default value, is declared as bounded text; every other textual column is unbounded. The distinction is required by backends whose unbounded text type is neither indexable nor defaultable, and is inert on backends where it is both.
 *
 * <h2>Tables</h2>
 * <ul>
 *   <li>{@code bans} - one row per issued sanction, with its measure, temporal window, behavioural mask, procedural windows, joinder parent, and lift disposition.</li>
 *   <li>{@code provisions} - additional cited rules of a sanction.</li>
 *   <li>{@code signals} - fingerprint signals captured against a sanction, with the scoring weight in effect at capture.</li>
 *   <li>{@code rules_cache} - denormalised rule registry for referential validation and historical display.</li>
 *   <li>{@code preferences} - per-staff report preferences.</li>
 *   <li>{@code audit} - append-only action log.</li>
 *   <li>{@code appeals} - appeal lifecycle.</li>
 *   <li>{@code chat_transcript} - persisted chat lines of a sanction.</li>
 *   <li>{@code sanction_trace} - decision inputs and outputs of a sanction.</li>
 *   <li>{@code ip_history} - per-account address observations.</li>
 *   <li>{@code case_notes} - internal notes.</li>
 *   <li>{@code evidence} - links to the evidence a sanction rests on; a removed record is kept under a removal mark.</li>
 *   <li>{@code sanction_revision} - the state of a sanction before each amendment.</li>
 *   <li>{@code staff_rank} - the last rank each staff account was seen with.</li>
 *   <li>{@code case_parties} - the parties of an appeal, each with its role, ground, and claim.</li>
 *   <li>{@code alam_firings} - automaton firing log.</li>
 *   <li>{@code usernames} - per-account name history.</li>
 *   <li>{@code signal_freq}, {@code corpus_stat} - fingerprint frequency aggregate and corpus size.</li>
 *   <li>{@code session_interval}, {@code activity_hist} - temporal audit trail backing session correlation.</li>
 *   <li>{@code signal_belief} - learned per-signal-type reliability.</li>
 *   <li>{@code fingerprint_exempt} - account pairs adjudicated as distinct persons, in canonical order.</li>
 *   <li>{@code directives}, {@code directive_cursor} - cross-instance effect propagation and per-instance consumption cursors.</li>
 *   <li>{@code alam_arming} - runtime arming decisions per automaton, layered over configuration.</li>
 *   <li>{@code schema_version} - single-row revision marker.</li>
 * </ul>
 */
public final class MigrationCatalog {

    private static final int UUID_LEN = 36;
    private static final int NAME_LEN = 32;
    private static final int RULE_LEN = 64;
    private static final int ACTOR_LEN = 64;
    private static final int IP_LEN = 45;
    private static final int VALUE_LEN = 255;
    private static final int LABEL_LEN = 24;
    private static final int BLOB_LEN = 1024;

    private static final Migration[] MIGRATIONS = {

            Migration.of(1, "baseline schema",
                    new CreateTable("schema_version", List.of(
                            Column.integerNotNull("singleton"),
                            Column.integerNotNull("version")),
                            List.of("PRIMARY KEY (singleton)", "CHECK (singleton = 0)")),
                    new Seed("schema_version", List.of("singleton", "version"),
                            List.of("0", "0")),
                    new CreateTable("bans", List.of(
                            Column.pk("id"),
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.text("layout"),
                            Column.key("rule", RULE_LEN),
                            Column.text("reason"),
                            Column.integerNotNull("issued_at"),
                            Column.integerDefault("expires_at", 0L),
                            Column.keyNotNull("staff", ACTOR_LEN),
                            Column.keyDefault("annotations", BLOB_LEN, "''"),
                            Column.integerDefault("active", 1L)),
                            List.of()),
                    CreateIndex.of("idx_bans_uuid", "bans", "uuid"),
                    CreateIndex.of("idx_bans_active", "bans", "active"),
                    CreateIndex.of("idx_bans_expiry", "bans", "expires_at"),
                    new CreateTable("signals", List.of(
                            Column.integerNotNull("ban_id"),
                            Column.integerNotNull("type"),
                            Column.keyNotNull("value", VALUE_LEN),
                            Column.real("weight")),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_signals_ban", "signals", "ban_id"),
                    CreateIndex.of("idx_signals_lookup", "signals", "type", "value"),
                    new CreateTable("rules_cache", List.of(
                            Column.keyNotNull("rule", RULE_LEN),
                            Column.text("description"),
                            Column.integerNotNull("content_hash")),
                            List.of("PRIMARY KEY (rule)"))),

            Migration.of(2, "measure, stays, provisions",
                    new AddColumn("bans", Column.keyDefault("measure", LABEL_LEN, "'CUSTODY'")),
                    new AddColumn("bans", Column.integerDefault("stayed", 0L)),
                    new AddColumn("bans", Column.integerDefault("stay_until", 0L)),
                    new AddColumn("bans", Column.text("link")),
                    CreateIndex.of("idx_bans_uuid_rule", "bans", "uuid", "rule"),
                    new CreateTable("provisions", List.of(
                            Column.integerNotNull("ban_id"),
                            Column.keyNotNull("rule", RULE_LEN)),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_provisions_ban", "provisions", "ban_id")),

            Migration.of(3, "behaviour mask and provisional flag",
                    new AddColumn("bans", Column.integerDefault("behaviour_mask", 0L)),
                    new AddColumn("bans", Column.integerDefault("provisional", 0L)),
                    CreateIndex.of("idx_bans_behaviour", "bans", "uuid", "behaviour_mask")),

            Migration.of(4, "decay window and appealability",
                    new AddColumn("bans", Column.integerDefault("decay_at", 0L)),
                    new AddColumn("bans", Column.integerDefault("appealable", 1L)),
                    CreateIndex.of("idx_bans_precedent", "bans", "uuid", "rule", "decay_at")),

            Migration.of(5, "staff preferences",
                    new CreateTable("preferences", List.of(
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.integerDefault("verbose", 1L)),
                            List.of("PRIMARY KEY (uuid)"))),

            Migration.of(6, "lift metadata and audit log",
                    new AddColumn("bans", Column.integerDefault("lifted_at", 0L)),
                    new AddColumn("bans", Column.key("lifted_by", ACTOR_LEN)),
                    new AddColumn("bans", Column.text("lift_reason")),
                    new CreateTable("audit", List.of(
                            Column.pk("id"),
                            Column.integer("ban_id"),
                            Column.keyNotNull("action", LABEL_LEN),
                            Column.keyNotNull("actor", ACTOR_LEN),
                            Column.integerNotNull("ts"),
                            Column.text("detail")),
                            List.of()),
                    CreateIndex.of("idx_audit_ban", "audit", "ban_id")),

            Migration.of(7, "appeals",
                    new CreateTable("appeals", List.of(
                            Column.pk("id"),
                            Column.integerNotNull("ban_id"),
                            Column.keyNotNull("appellant", ACTOR_LEN),
                            Column.text("text"),
                            Column.keyDefault("status", 16, "'PENDING'"),
                            Column.text("verdict"),
                            Column.key("reviewer", ACTOR_LEN),
                            Column.integerNotNull("created_at"),
                            Column.integerDefault("decided_at", 0L)),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_appeals_ban", "appeals", "ban_id"),
                    CreateIndex.of("idx_appeals_status", "appeals", "status")),

            Migration.of(8, "joinder and probation",
                    new AddColumn("bans", Column.integerDefault("parent_id", 0L)),
                    new AddColumn("bans", Column.integerDefault("probation_until", 0L)),
                    CreateIndex.of("idx_bans_parent", "bans", "parent_id"),
                    CreateIndex.of("idx_bans_probation", "bans", "uuid", "rule",
                            "probation_until")),

            Migration.of(9, "transcripts, traces, address history, notes, firings",
                    new CreateTable("chat_transcript", List.of(
                            Column.integerNotNull("ban_id"),
                            Column.integerNotNull("seq"),
                            Column.integerNotNull("ts"),
                            Column.text("message")),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_transcript_ban", "chat_transcript", "ban_id"),
                    new CreateTable("sanction_trace", List.of(
                            Column.integerNotNull("ban_id"),
                            Column.integerDefault("prior_sanctions", 0L),
                            Column.integerDefault("prior_warnings", 0L),
                            Column.integerDefault("in_probation", 0L),
                            Column.integerDefault("escalated", 0L),
                            Column.integerDefault("ladder_index", 0L),
                            Column.integerDefault("base_ms", 0L),
                            Column.integerDefault("final_ms", 0L),
                            Column.integerDefault("warn_downgrade", 0L)),
                            List.of("PRIMARY KEY (ban_id)",
                                    "FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    new CreateTable("ip_history", List.of(
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.keyNotNull("ip", IP_LEN),
                            Column.integerNotNull("first_seen"),
                            Column.integerNotNull("last_seen"),
                            Column.integerDefault("hits", 1L)),
                            List.of("PRIMARY KEY (uuid, ip)")),
                    CreateIndex.of("idx_iphist_ip", "ip_history", "ip"),
                    new CreateTable("case_notes", List.of(
                            Column.pk("id"),
                            Column.integer("ban_id"),
                            Column.key("uuid", UUID_LEN),
                            Column.keyNotNull("author", ACTOR_LEN),
                            Column.text("text"),
                            Column.integerNotNull("ts")),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_notes_ban", "case_notes", "ban_id"),
                    CreateIndex.of("idx_notes_uuid", "case_notes", "uuid"),
                    new CreateTable("alam_firings", List.of(
                            Column.pk("id"),
                            Column.keyNotNull("automaton", ACTOR_LEN),
                            Column.keyNotNull("rule", ACTOR_LEN),
                            Column.keyNotNull("event", LABEL_LEN),
                            Column.key("subject", UUID_LEN),
                            Column.keyNotNull("decision", 16),
                            Column.integerDefault("dry_run", 0L),
                            Column.integer("ban_id"),
                            Column.integerNotNull("ts")),
                            List.of()),
                    CreateIndex.of("idx_firings_automaton", "alam_firings", "automaton")),

            Migration.of(11, "subject names and username history",
                    new AddColumn("bans", Column.keyDefault("subject_name", ACTOR_LEN, "''")),
                    new CreateTable("usernames", List.of(
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.keyNotNull("name", NAME_LEN),
                            Column.integerNotNull("first_seen"),
                            Column.integerNotNull("last_seen")),
                            List.of("PRIMARY KEY (uuid, name)")),
                    CreateIndex.of("idx_usernames_uuid", "usernames", "uuid"),
                    CreateIndex.of("idx_usernames_name", "usernames", "name")),

            Migration.of(12, "fingerprint aggregates, session intervals, activity, beliefs",
                    new CreateTable("signal_freq", List.of(
                            Column.integerNotNull("type"),
                            Column.keyNotNull("value", VALUE_LEN),
                            Column.integerNotNull("account_count")),
                            List.of("PRIMARY KEY (type, value)")),
                    new CreateTable("corpus_stat", List.of(
                            Column.integerNotNull("singleton"),
                            Column.integerDefault("total_accounts", 0L)),
                            List.of("PRIMARY KEY (singleton)", "CHECK (singleton = 0)")),
                    new Seed("corpus_stat", List.of("singleton", "total_accounts"),
                            List.of("0", "0")),
                    new CreateTable("session_interval", List.of(
                            Column.pk("id"),
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.key("ip", IP_LEN),
                            Column.integerNotNull("login_at"),
                            Column.integerDefault("logout_at", 0L)),
                            List.of()),
                    CreateIndex.of("idx_sess_uuid", "session_interval", "uuid"),
                    CreateIndex.of("idx_sess_ip", "session_interval", "ip"),
                    CreateIndex.of("idx_sess_open", "session_interval", "uuid", "logout_at"),
                    new CreateTable("activity_hist", List.of(
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.integerNotNull("hour"),
                            Column.integerDefault("hits", 0L)),
                            List.of("PRIMARY KEY (uuid, hour)")),
                    new CreateTable("signal_belief", List.of(
                            Column.integerNotNull("type"),
                            Column.real("alpha"),
                            Column.real("beta"),
                            Column.integerDefault("updated_at", 0L)),
                            List.of("PRIMARY KEY (type)"))),

            Migration.of(13, "network directives and issuance attribution",
                    new AddColumn("bans", Column.keyDefault("server_id", ACTOR_LEN, "''")),
                    new CreateTable("directives", List.of(
                            Column.pk("id"),
                            Column.keyNotNull("origin", ACTOR_LEN),
                            Column.key("target", ACTOR_LEN),
                            Column.keyNotNull("kind", LABEL_LEN),
                            Column.keyDefault("subject", UUID_LEN, "''"),
                            Column.keyDefault("payload", BLOB_LEN, "''"),
                            Column.integerNotNull("created_at"),
                            Column.integerNotNull("expires_at")),
                            List.of()),
                    CreateIndex.of("idx_directives_expiry", "directives", "expires_at"),
                    new CreateTable("directive_cursor", List.of(
                            Column.keyNotNull("server_id", ACTOR_LEN),
                            Column.integerDefault("last_id", 0L)),
                            List.of("PRIMARY KEY (server_id)"))),

            Migration.of(14, "procedural windows: suspension, review, expungement",
                    new AddColumn("bans", Column.integerDefault("suspended", 0L)),
                    new AddColumn("bans", Column.integerDefault("suspend_until", 0L)),
                    new AddColumn("bans", Column.integerDefault("expunge_at", 0L)),
                    new AddColumn("bans", Column.integerDefault("review_at", 0L)),
                    CreateIndex.of("idx_bans_suspended", "bans", "uuid", "rule", "suspended"),
                    CreateIndex.of("idx_bans_review", "bans", "review_at")),

            Migration.of(15, "lift kinds",
                    new AddColumn("bans", Column.integerDefault("lift_kind", 0L))),

            Migration.of(16, "retention and access-path indexes",
                    CreateIndex.of("idx_bans_issued", "bans", "issued_at"),
                    CreateIndex.of("idx_bans_uuid_active", "bans", "uuid", "active"),
                    CreateIndex.of("idx_bans_staff", "bans", "staff"),
                    CreateIndex.of("idx_bans_stay", "bans", "stayed", "stay_until"),
                    CreateIndex.of("idx_bans_suspend", "bans", "suspended", "suspend_until"),
                    CreateIndex.of("idx_audit_ts", "audit", "ts"),
                    CreateIndex.of("idx_audit_action", "audit", "action"),
                    CreateIndex.of("idx_sess_login", "session_interval", "login_at"),
                    CreateIndex.of("idx_firings_ts", "alam_firings", "ts"),
                    CreateIndex.of("idx_iphist_seen", "ip_history", "last_seen")),

            Migration.of(17, "distinct-person exemptions",
                    new CreateTable("fingerprint_exempt", List.of(
                            Column.keyNotNull("uuid_a", UUID_LEN),
                            Column.keyNotNull("uuid_b", UUID_LEN),
                            Column.keyNotNull("author", ACTOR_LEN),
                            Column.integerNotNull("ts")),
                            List.of("PRIMARY KEY (uuid_a, uuid_b)"))),

            Migration.of(18, "runtime automaton arming",
                    new CreateTable("alam_arming", List.of(
                            Column.keyNotNull("automaton", ACTOR_LEN),
                            Column.integerDefault("armed", 0L),
                            Column.keyNotNull("actor", ACTOR_LEN),
                            Column.integerNotNull("ts")),
                            List.of("PRIMARY KEY (automaton)"))),

            Migration.of(19, "issuing actor",
                    new AddColumn("bans", Column.keyDefault("issued_by", ACTOR_LEN, "''"))),

            Migration.of(20, "appeal rounds",
                    new AddColumn("bans", Column.integerDefault("appeal_reopened_at", 0L))),

            Migration.of(21, "term assignment: departure ground, credited time, term start",
                    new AddColumn("sanction_trace", Column.text("departure")),
                    new AddColumn("sanction_trace", Column.integerDefault("credited_ms", 0L)),
                    new AddColumn("bans", Column.integerDefault("starts_at", 0L))),

            Migration.of(22, "evidence records",
                    new CreateTable("evidence", List.of(
                            Column.pk("id"),
                            Column.integerNotNull("ban_id"),
                            Column.keyNotNull("url", BLOB_LEN),
                            Column.keyDefault("type", LABEL_LEN, "''"),
                            Column.keyNotNull("added_by", ACTOR_LEN),
                            Column.integerNotNull("ts")),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_evidence_ban", "evidence", "ban_id")),

            Migration.of(23, "evidence author rank",
                    new AddColumn("evidence", Column.keyDefault("added_rank", ACTOR_LEN, "''"))),

            Migration.of(24, "second signature",
                    new AddColumn("bans", Column.integerDefault("cosign_until", 0L)),
                    new AddColumn("bans", Column.key("cosign_by", ACTOR_LEN)),
                    CreateIndex.of("idx_bans_cosign", "bans", "cosign_until")),

            // The rank column is named rank_id: the bare word is reserved on one of the supported backends.
            Migration.of(25, "court of record: sanction revisions, evidence removal marks, rank cache",
                    new CreateTable("sanction_revision", List.of(
                            Column.pk("id"),
                            Column.integerNotNull("ban_id"),
                            Column.integerNotNull("ts"),
                            Column.keyNotNull("actor", ACTOR_LEN),
                            Column.key("rule", RULE_LEN),
                            Column.text("reason"),
                            Column.integerDefault("expires_at", 0L),
                            Column.text("provisions"),
                            Column.integerDefault("provisional", 0L),
                            Column.integerDefault("credited_ms", 0L),
                            Column.keyNotNull("measure", LABEL_LEN),
                            Column.integerDefault("behaviour_mask", 0L),
                            Column.integerDefault("active", 0L),
                            Column.integerDefault("starts_at", 0L)),
                            List.of("FOREIGN KEY (ban_id) REFERENCES bans (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_revision_ban", "sanction_revision", "ban_id"),
                    new AddColumn("evidence", Column.integerDefault("removed_at", 0L)),
                    new AddColumn("evidence", Column.key("removed_by", ACTOR_LEN)),
                    new CreateTable("staff_rank", List.of(
                            Column.keyNotNull("uuid", UUID_LEN),
                            Column.keyNotNull("name", NAME_LEN),
                            Column.keyNotNull("rank_id", ACTOR_LEN),
                            Column.integerNotNull("ts")),
                            List.of("PRIMARY KEY (uuid)"))),

            Migration.of(26, "appeal grounds and parties",
                    new AddColumn("appeals", Column.keyDefault("action", LABEL_LEN, "'ISSUANCE'")),
                    new AddColumn("appeals", Column.keyDefault("ground", LABEL_LEN, "'MERITS'")),
                    new CreateTable("case_parties", List.of(
                            Column.pk("id"),
                            Column.integerNotNull("appeal_id"),
                            Column.keyDefault("uuid", UUID_LEN, "''"),
                            Column.keyNotNull("name", ACTOR_LEN),
                            Column.keyNotNull("role", LABEL_LEN),
                            Column.keyNotNull("ground", LABEL_LEN),
                            Column.keyDefault("claim", LABEL_LEN, "'OPEN'"),
                            Column.text("text"),
                            Column.integerNotNull("ts")),
                            List.of("FOREIGN KEY (appeal_id) REFERENCES appeals (id) ON DELETE CASCADE")),
                    CreateIndex.of("idx_parties_appeal", "case_parties", "appeal_id"))
    };

    private MigrationCatalog() {
    }

    /**
     * Returns the ordered revision array. The returned reference is the live internal array and must be treated as read-only.
     *
     * @return the catalogue
     */
    public static Migration[] migrations() {
        return MIGRATIONS;
    }

    /**
     * Returns the highest revision the catalogue defines.
     *
     * @return the target schema version
     */
    public static int targetVersion() {
        return MIGRATIONS.length == 0 ? 0 : MIGRATIONS[MIGRATIONS.length - 1].version();
    }
}