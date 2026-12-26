package org.synergyst.minutiae.storage.sql;

import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.fingerprint.MatchingSignalRow;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.storage.*;
import org.synergyst.minutiae.storage.migration.MigrationRunner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Relational {@link Storage} implementation.
 *
 * <p>The class is a facade. It owns the physical resources (driver, pool, schema) and delegates every operation to one of six area stores: sanctions, appeals, fingerprint, directives, audit, and directory. The stores share a {@link SqlSession}, through which all work is dispatched to the asynchronous scheduler; no method of this class blocks the calling thread on I/O.
 *
 * <p>The query surface of the stores is written once against the portable subset of SQL. Everything outside that subset is delegated to the injected {@link SqlDialect}: data definition, conflict resolution, case-insensitive comparison, and row-count bounding on deletion.
 *
 * <p>On boot the driver is loaded, the pool is opened, schema revisions are applied against a single borrowed connection, the resulting version is cached for synchronous retrieval, and the stores are created. A method invoked before boot fails, since the stores do not exist yet.
 */
public final class SqlStorage implements Storage {

    private final KernelLogger log;
    private final StorageConfig config;
    private final SqlDialect dialect;
    private final AsyncScheduler scheduler;
    private final Path dataFolder;

    private ConnectionPool pool;
    private SqlSession session;
    private SanctionStore sanctions;
    private AppealStore appeals;
    private FingerprintStore fingerprints;
    private DirectiveStore directives;
    private AuditStore audit;
    private DirectoryStore directory;
    private volatile int schemaVersion;

    /**
     * Creates the storage; no resource is opened until {@link #boot()}.
     *
     * @param log        diagnostic logger
     * @param config     storage configuration
     * @param dialect    the dialect of the selected backend
     * @param scheduler  scheduler on which every operation runs
     * @param dataFolder the plugin data folder, for file-backed backends
     */
    public SqlStorage(final KernelLogger log,
                      final StorageConfig config,
                      final SqlDialect dialect,
                      final AsyncScheduler scheduler,
                      final Path dataFolder) {
        this.log = log;
        this.config = config;
        this.dialect = dialect;
        this.scheduler = scheduler;
        this.dataFolder = dataFolder;
    }

    @Override
    public String tag() {
        return "storage";
    }

    @Override
    public void boot() {
        loadDriver();
        final String jdbcUrl = dialect.jdbcUrl(config, dataFolder);
        if (dialect.name().equals("SQLITE")) {
            ensureDatabaseDirectory(jdbcUrl);
        }
        log.info("storage", "backend=%s url=%s", dialect.name(), redact(jdbcUrl));

        this.pool = new ConnectionPool(log, dialect, config, jdbcUrl);

        // Migration runs on the booting thread before any store exists, so no operation can observe a schema that is half applied.
        final Connection connection = pool.borrow();
        try {
            this.schemaVersion = new MigrationRunner(log, dialect).migrate(connection);
        } finally {
            pool.release(connection);
        }

        this.session = new SqlSession(log, pool, scheduler, dialect);
        this.sanctions = new SanctionStore(session);
        this.appeals = new AppealStore(session);
        this.fingerprints = new FingerprintStore(session);
        this.directives = new DirectiveStore(session);
        this.audit = new AuditStore(session);
        this.directory = new DirectoryStore(session);
        log.info("storage", "online; schema version=%d", schemaVersion);
    }

    @Override
    public void shutdown() {
        if (pool != null) {
            pool.close();
        }
    }

    @Override
    public int schemaVersion() {
        return schemaVersion;
    }

    @Override
    public CompletableFuture<StoragePing> ping() {
        final long start = System.nanoTime();
        // The probe never completes exceptionally: a failure of the round trip is the answer the caller asked for.
        return session.<Boolean>call("ping", c -> {
            try (final Statement st = c.createStatement();
                 final ResultSet rs = st.executeQuery("SELECT 1")) {
                return rs.next() && rs.getInt(1) == 1;
            }
        }).handle((ok, err) -> {
            if (err != null) {
                log.warn("storage", "ping failed: %s", err.getMessage());
            }
            return new StoragePing(err == null && ok, System.nanoTime() - start, err == null ? schemaVersion : -1);
        });
    }

    // ----------------------------------------------------------------------
    // Sanctions
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<Long> persistSanction(final SanctionRow row, final List<String> extraProvisions) {
        return sanctions.persistSanction(row, extraProvisions);
    }

    @Override
    public CompletableFuture<Precedent> precedent(final String uuid, final String rule, final long now) {
        return sanctions.precedent(uuid, rule, now);
    }

    @Override
    public CompletableFuture<Precedent> chainPrecedent(final long nodeId, final long now) {
        return sanctions.chainPrecedent(nodeId, now);
    }

    @Override
    public CompletableFuture<Integer> activateStays(final String uuid, final long now) {
        return sanctions.activateStays(uuid, now);
    }

    @Override
    public CompletableFuture<Integer> activateSuspended(final String uuid, final String rule, final long now) {
        return sanctions.activateSuspended(uuid, rule, now);
    }

    @Override
    public CompletableFuture<SweepResult> deactivateExpired(final long now) {
        return sanctions.deactivateExpired(now);
    }

    @Override
    public CompletableFuture<ActiveBan> activeConnectionBan(final String uuid, final long now) {
        return sanctions.activeConnectionBan(uuid, now);
    }

    @Override
    public CompletableFuture<List<BehaviourRow>> activeBehaviours(final String uuid, final long now) {
        return sanctions.activeBehaviours(uuid, now);
    }

    @Override
    public CompletableFuture<List<SanctionView>> claimReviewDue(final long now, final int limit) {
        return sanctions.claimReviewDue(now, limit);
    }

    @Override
    public CompletableFuture<AmendResult> amendSanction(final long id, final String rule, final String reason,
                                                        final Long expiresAt, final List<String> counts,
                                                        final String actor, final long now) {
        return sanctions.amendSanction(id, rule, reason, expiresAt, counts, actor, now);
    }

    @Override
    public CompletableFuture<Integer> liftSanction(final long id, final String actor, final long at,
                                                   final String reason, final int liftKind,
                                                   final long probationUntil) {
        return sanctions.liftSanction(id, actor, at, reason, liftKind, probationUntil);
    }

    @Override
    public CompletableFuture<Integer> countLiftable(final BulkCriterion criterion, final String value) {
        return sanctions.countLiftable(criterion, value);
    }

    @Override
    public CompletableFuture<Integer> bulkLift(final BulkCriterion criterion, final String value,
                                               final String actor, final long at, final String reason) {
        return sanctions.bulkLift(criterion, value, actor, at, reason);
    }

    @Override
    public CompletableFuture<Integer> unliftSanction(final long id, final String actor, final long at,
                                                     final String reason) {
        return sanctions.unliftSanction(id, actor, at, reason);
    }

    @Override
    public CompletableFuture<SanctionView> findSanction(final long id) {
        return sanctions.findSanction(id);
    }

    @Override
    public CompletableFuture<SanctionView> findVisibleSanction(final long id) {
        return sanctions.findVisibleSanction(id);
    }

    @Override
    public CompletableFuture<List<SanctionView>> listSanctions(final String uuid, final int limit, final int offset,
                                                               final boolean includeExpunged) {
        return sanctions.listSanctions(uuid, limit, offset, includeExpunged);
    }

    @Override
    public CompletableFuture<Integer> countSanctions(final String uuid, final boolean includeExpunged) {
        return sanctions.countSanctions(uuid, includeExpunged);
    }

    @Override
    public CompletableFuture<List<SanctionView>> listByStaff(final String staff, final int limit, final int offset) {
        return sanctions.listByStaff(staff, limit, offset);
    }

    @Override
    public CompletableFuture<List<SanctionView>> listByRule(final String rule, final int limit, final int offset) {
        return sanctions.listByRule(rule, limit, offset);
    }

    @Override
    public CompletableFuture<List<SanctionView>> listRecent(final int limit, final int offset) {
        return sanctions.listRecent(limit, offset);
    }

    @Override
    public CompletableFuture<List<SanctionView>> sanctionsForSignalValue(final int type, final String value,
                                                                         final int limit, final int offset) {
        return sanctions.sanctionsForSignalValue(type, value, limit, offset);
    }

    @Override
    public CompletableFuture<List<SanctionView>> chainNodes(final long anyId) {
        return sanctions.chainNodes(anyId);
    }

    @Override
    public CompletableFuture<List<String>> distinctSubjects(final int limit, final int offset) {
        return sanctions.distinctSubjects(limit, offset);
    }

    @Override
    public CompletableFuture<List<String>> listProvisions(final long banId) {
        return sanctions.listProvisions(banId);
    }

    @Override
    public CompletableFuture<StatsRow> stats() {
        return sanctions.stats();
    }

    @Override
    public CompletableFuture<Long> recentUnderRule(final String uuid, final String rule, final long since) {
        return sanctions.recentUnderRule(uuid, rule, since);
    }

    @Override
    public CompletableFuture<Long> latestExpiry(final String uuid, final String measure, final long now) {
        return sanctions.latestExpiry(uuid, measure, now);
    }

    @Override
    public CompletableFuture<Integer> cosignSanction(final long id, final String actor, final long at) {
        return sanctions.cosignSanction(id, actor, at);
    }

    @Override
    public CompletableFuture<List<SanctionView>> claimUnsigned(final long now, final String actor, final int limit) {
        return sanctions.claimUnsigned(now, actor, limit);
    }

    @Override
    public CompletableFuture<List<RevisionRow>> listRevisions(final long banId) {
        return sanctions.listRevisions(banId);
    }

    // ----------------------------------------------------------------------
    // Appeals
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<FilingResult> fileAppeal(final AppealFiling filing) {
        return appeals.fileAppeal(filing);
    }

    @Override
    public CompletableFuture<List<PartyRow>> listParties(final long appealId) {
        return appeals.listParties(appealId);
    }

    @Override
    public CompletableFuture<Long> pendingAppeal(final long banId) {
        return appeals.pendingAppeal(banId);
    }

    @Override
    public CompletableFuture<Integer> countPendingAppeals() {
        return appeals.countPendingAppeals();
    }

    @Override
    public CompletableFuture<List<AppealView>> listPendingAppeals(final int limit, final int offset) {
        return appeals.listPendingAppeals(limit, offset);
    }

    @Override
    public CompletableFuture<List<AppealView>> listAppeals(final int limit, final int offset) {
        return appeals.listAppeals(limit, offset);
    }

    @Override
    public CompletableFuture<AppealView> findAppeal(final long id) {
        return appeals.findAppeal(id);
    }

    @Override
    public CompletableFuture<Integer> decideAppeal(final long id, final String status, final String verdict,
                                                   final String reviewer, final long now) {
        return appeals.decideAppeal(id, status, verdict, reviewer, now);
    }

    @Override
    public CompletableFuture<List<AppealView>> appealRound(final long banId) {
        return appeals.appealRound(banId);
    }

    @Override
    public CompletableFuture<Integer> closeAppeals(final long id, final String actor, final long at,
                                                   final String detail) {
        return appeals.closeAppeals(id, actor, at, detail);
    }

    @Override
    public CompletableFuture<Integer> reopenAppeals(final long id, final String actor, final long at,
                                                    final String detail) {
        return appeals.reopenAppeals(id, actor, at, detail);
    }

    // ----------------------------------------------------------------------
    // Fingerprint
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<Void> persistSignals(final long banId, final int[] types, final String[] values,
                                                  final double[] weights) {
        return fingerprints.persistSignals(banId, types, values, weights);
    }

    @Override
    public CompletableFuture<List<SignalRow>> listSignals(final long banId) {
        return fingerprints.listSignals(banId);
    }

    @Override
    public CompletableFuture<List<MatchingSignalRow>> matchingSignals(final int[] types, final String[] values,
                                                                     final long now) {
        return fingerprints.matchingSignals(types, values, now);
    }

    @Override
    public CompletableFuture<List<String>> distinctSignalValues(final int type, final int limit, final int offset) {
        return fingerprints.distinctSignalValues(type, limit, offset);
    }

    @Override
    public CompletableFuture<List<String>> accountsForSignalValue(final int type, final String value) {
        return fingerprints.accountsForSignalValue(type, value);
    }

    @Override
    public CompletableFuture<List<String>> coincidentAccounts(final String uuid) {
        return fingerprints.coincidentAccounts(uuid);
    }

    @Override
    public CompletableFuture<List<SignalLinkRow>> listSignalLinks(final int limit) {
        return fingerprints.listSignalLinks(limit);
    }

    @Override
    public CompletableFuture<Void> refreshFrequencyAggregate() {
        return fingerprints.refreshFrequencyAggregate();
    }

    @Override
    public CompletableFuture<List<SignalFreqRow>> loadFrequencies(final int limit) {
        return fingerprints.loadFrequencies(limit);
    }

    @Override
    public CompletableFuture<Long> corpusSize() {
        return fingerprints.corpusSize();
    }

    @Override
    public CompletableFuture<List<BeliefRow>> loadBeliefs() {
        return fingerprints.loadBeliefs();
    }

    @Override
    public CompletableFuture<Void> saveBelief(final int type, final double alpha, final double beta, final long now) {
        return fingerprints.saveBelief(type, alpha, beta, now);
    }

    @Override
    public CompletableFuture<Void> addExemption(final String uuidA, final String uuidB, final String author,
                                                final long ts) {
        return fingerprints.addExemption(uuidA, uuidB, author, ts);
    }

    @Override
    public CompletableFuture<Integer> removeExemption(final String uuidA, final String uuidB) {
        return fingerprints.removeExemption(uuidA, uuidB);
    }

    @Override
    public CompletableFuture<List<ExemptionRow>> loadExemptions(final int limit) {
        return fingerprints.loadExemptions(limit);
    }

    @Override
    public CompletableFuture<Long> openSessionInterval(final String uuid, final String ip, final long at) {
        return fingerprints.openSessionInterval(uuid, ip, at);
    }

    @Override
    public CompletableFuture<Integer> closeSessionIntervals(final String uuid, final long at) {
        return fingerprints.closeSessionIntervals(uuid, at);
    }

    @Override
    public CompletableFuture<List<SessionIntervalRow>> listSessionIntervals(final String uuid, final int limit) {
        return fingerprints.listSessionIntervals(uuid, limit);
    }

    @Override
    public CompletableFuture<Void> recordActivityHour(final String uuid, final int hour) {
        return fingerprints.recordActivityHour(uuid, hour);
    }

    @Override
    public CompletableFuture<long[]> hourHistogram(final String uuid) {
        return fingerprints.hourHistogram(uuid);
    }

    @Override
    public CompletableFuture<Void> recordAddress(final String uuid, final String ip, final long now) {
        return fingerprints.recordAddress(uuid, ip, now);
    }

    @Override
    public CompletableFuture<List<AddressRow>> listAddresses(final String uuid, final int limit) {
        return fingerprints.listAddresses(uuid, limit);
    }

    // ----------------------------------------------------------------------
    // Directives
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<Long> publishDirective(final String origin, final String target, final String kind,
                                                    final String subject, final String payload, final long now,
                                                    final long ttlMs) {
        return directives.publishDirective(origin, target, kind, subject, payload, now, ttlMs);
    }

    @Override
    public CompletableFuture<List<DirectiveRow>> pollDirectives(final String serverId, final long afterId,
                                                                final long now, final int limit) {
        return directives.pollDirectives(serverId, afterId, now, limit);
    }

    @Override
    public CompletableFuture<Long> directiveCursor(final String serverId) {
        return directives.directiveCursor(serverId);
    }

    @Override
    public CompletableFuture<Void> saveDirectiveCursor(final String serverId, final long lastId) {
        return directives.saveDirectiveCursor(serverId, lastId);
    }

    @Override
    public CompletableFuture<Long> maxDirectiveId() {
        return directives.maxDirectiveId();
    }

    @Override
    public CompletableFuture<Integer> purgeDirectives(final long now) {
        return directives.purgeDirectives(now);
    }

    @Override
    public CompletableFuture<Void> saveArming(final String automaton, final boolean armed, final String actor,
                                              final long ts) {
        return directives.saveArming(automaton, armed, actor, ts);
    }

    @Override
    public CompletableFuture<List<ArmingRow>> loadArming() {
        return directives.loadArming();
    }

    // ----------------------------------------------------------------------
    // Audit
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<Void> recordAudit(final Long banId, final String action, final String actor,
                                               final long ts, final String detail) {
        return audit.recordAudit(banId, action, actor, ts, detail);
    }

    @Override
    public CompletableFuture<List<AuditRow>> listAudit(final Long banId, final int limit, final int offset) {
        return audit.listAudit(banId, limit, offset);
    }

    @Override
    public CompletableFuture<List<AuditRow>> listAuditByAction(final String action, final int limit,
                                                               final int offset) {
        return audit.listAuditByAction(action, limit, offset);
    }

    @Override
    public CompletableFuture<Long> addCaseNote(final Long banId, final String uuid, final String author,
                                               final String text, final long ts) {
        return audit.addCaseNote(banId, uuid, author, text, ts);
    }

    @Override
    public CompletableFuture<Void> persistTranscript(final long banId, final long[] stamps, final String[] bodies) {
        return audit.persistTranscript(banId, stamps, bodies);
    }

    @Override
    public CompletableFuture<List<ChatTranscriptRow>> listTranscript(final long banId) {
        return audit.listTranscript(banId);
    }

    @Override
    public CompletableFuture<Void> persistTrace(final SanctionTraceRow row) {
        return audit.persistTrace(row);
    }

    @Override
    public CompletableFuture<SanctionTraceRow> findTrace(final long banId) {
        return audit.findTrace(banId);
    }

    @Override
    public CompletableFuture<Void> recordFiring(final FiringRow row) {
        return audit.recordFiring(row);
    }

    @Override
    public CompletableFuture<List<AutomatonStat>> automatonStats(final int limit) {
        return audit.automatonStats(limit);
    }

    @Override
    public CompletableFuture<List<FiringRow>> listFirings(final String automaton, final int limit, final int offset) {
        return audit.listFirings(automaton, limit, offset);
    }

    @Override
    public CompletableFuture<PruneResult> pruneRetention(final RetentionConfig retention, final long now) {
        return audit.pruneRetention(retention, now);
    }

    @Override
    public CompletableFuture<Long> addEvidence(final long banId, final String url, final String type,
                                               final String addedBy, final String rank, final long ts) {
        return audit.addEvidence(banId, url, type, addedBy, rank, ts);
    }

    @Override
    public CompletableFuture<List<EvidenceRow>> listEvidence(final long banId) {
        return audit.listEvidence(banId);
    }

    @Override
    public CompletableFuture<Integer> removeEvidence(final long banId, final long evidenceId, final String actor,
                                                     final long ts) {
        return audit.removeEvidence(banId, evidenceId, actor, ts);
    }

    @Override
    public CompletableFuture<List<EvidenceRow>> listAllEvidence(final long banId) {
        return audit.listAllEvidence(banId);
    }

    @Override
    public CompletableFuture<Integer> restoreEvidence(final long banId, final long evidenceId, final String actor,
                                                      final long ts) {
        return audit.restoreEvidence(banId, evidenceId, actor, ts);
    }

    @Override
    public CompletableFuture<Integer> purgeEvidence(final long banId, final long evidenceId, final String actor,
                                                    final long ts) {
        return audit.purgeEvidence(banId, evidenceId, actor, ts);
    }

    // ----------------------------------------------------------------------
    // Directory
    // ----------------------------------------------------------------------

    @Override
    public CompletableFuture<RuleSyncResult> syncRuleCache(final String[] ids, final String[] descriptions,
                                                           final int[] hashes) {
        return directory.syncRuleCache(ids, descriptions, hashes);
    }

    @Override
    public CompletableFuture<Boolean> getVerbose(final String uuid) {
        return directory.getVerbose(uuid);
    }

    @Override
    public CompletableFuture<Void> setVerbose(final String uuid, final boolean verbose) {
        return directory.setVerbose(uuid, verbose);
    }

    @Override
    public CompletableFuture<Void> recordUsername(final String uuid, final String name, final long now) {
        return directory.recordUsername(uuid, name, now);
    }

    @Override
    public CompletableFuture<String> resolveName(final String uuid) {
        return directory.resolveName(uuid);
    }

    @Override
    public CompletableFuture<String> resolveUuidByName(final String name) {
        return directory.resolveUuidByName(name);
    }

    @Override
    public CompletableFuture<Map<String, String>> warmNames(final int limit) {
        return directory.warmNames(limit);
    }

    @Override
    public CompletableFuture<Void> saveRank(final String uuid, final String name, final String rank, final long ts) {
        return directory.saveRank(uuid, name, rank, ts);
    }

    @Override
    public CompletableFuture<List<RankRow>> loadRanks(final int limit) {
        return directory.loadRanks(limit);
    }

    // ----------------------------------------------------------------------
    // Boot helpers
    // ----------------------------------------------------------------------

    private void ensureDatabaseDirectory(final String jdbcUrl) {
        final Path file = Path.of(jdbcUrl.substring("jdbc:sqlite:".length()));
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
        } catch (final IOException e) {
            throw new StorageException("failed to create database directory", e);
        }
    }

    private void loadDriver() {
        try {
            Class.forName(dialect.driverClass());
        } catch (final ClassNotFoundException e) {
            throw new StorageException("JDBC driver " + dialect.driverClass()
                    + " is not present on the classpath; the " + dialect.driverCoordinate()
                    + " artefact is required for the " + dialect.name() + " backend", e);
        }
    }

    /** Cuts the query part off a connection URL before it is logged: driver properties may carry credentials. */
    private static String redact(final String jdbcUrl) {
        final int q = jdbcUrl.indexOf('?');
        return q < 0 ? jdbcUrl : jdbcUrl.substring(0, q);
    }
}