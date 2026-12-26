package org.synergyst.minutiae.execute;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;
import org.synergyst.minutiae.async.AsyncScheduler;
import org.synergyst.minutiae.config.StorageConfig;
import org.synergyst.minutiae.log.KernelLogger;
import org.synergyst.minutiae.message.Arg;
import org.synergyst.minutiae.message.MessageKey;
import org.synergyst.minutiae.message.MessageService;
import org.synergyst.minutiae.notify.NotificationService;
import org.synergyst.minutiae.notify.NotifyConfig;
import org.synergyst.minutiae.storage.AppealFiling;
import org.synergyst.minutiae.storage.AppealGround;
import org.synergyst.minutiae.storage.AppealView;
import org.synergyst.minutiae.storage.PartyRole;
import org.synergyst.minutiae.storage.AuditRow;
import org.synergyst.minutiae.storage.SanctionRows;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.storage.sql.SqlStorage;
import org.synergyst.minutiae.storage.sql.SqliteDialect;
import org.synergyst.minutiae.web.WebCommandSender;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the behaviour of the appeal decision path: the pending guard, both recusals and the console exemption, the gate ahead of an acceptance, the closure after a last or final denial, and reopening. Storage is a file-backed SQLite database; the lift path is a recording implementation, the main-thread executor runs tasks in place, and no notification channel is configured.
 */
final class AppealDecisionTest {

    private static final KernelLogger LOG =
            new KernelLogger(LoggerFactory.getLogger("test"), System.nanoTime(), false);

    /** One call of the lift path. */
    private record Lifted(String actor, long id, LiftKind kind, String reason) {
    }

    /** A lift path that records what it is asked and answers the gate as configured. */
    private static final class RecordingLift implements LiftPath {

        private final List<Lifted> lifted = new CopyOnWriteArrayList<>();
        private final AtomicInteger gated = new AtomicInteger();
        private volatile boolean admits = true;

        @Override
        public boolean gate(final CommandSender actor, final SanctionView view) {
            gated.incrementAndGet();
            return admits;
        }

        @Override
        public void lift(final CommandSender actor, final long id, final LiftKind kind, final String reason) {
            lifted.add(new Lifted(actor.getName(), id, kind, reason));
        }
    }

    @TempDir
    Path dir;

    private final Map<String, CommandSender> online = new ConcurrentHashMap<>();
    private final RecordingLift lift = new RecordingLift();
    private volatile AppealConfig limits = new AppealConfig(2, 0L);

    private AsyncScheduler scheduler;
    private SqlStorage storage;
    private MessageService messages;
    private AppealDecision decision;
    private long clock = 2_000L;

    @BeforeEach
    void boot() {
        scheduler = new AsyncScheduler(LOG);
        final StorageConfig config = new StorageConfig("SQLITE", "test.db", "127.0.0.1", 3306,
                "minutiae", "minutiae", "", "", 2, 5_000L, 5_000L, false);
        storage = new SqlStorage(LOG, config, new SqliteDialect(), scheduler, dir);
        storage.boot();
        messages = new MessageService(LOG, dir.toFile(), name -> {
        }, name -> AppealDecisionTest.class.getClassLoader().getResourceAsStream(name), "en", false, 32);
        messages.boot();
        // Without a channel and without default channels a dispatch delivers nothing, so the service needs no plugin.
        final NotificationService notifications = new NotificationService(
                LOG, messages, scheduler, new NotifyConfig(Map.of(), List.of()), null);
        decision = new AppealDecision(LOG, storage, messages, notifications, lift, () -> limits,
                Runnable::run, online::get);
    }

    @AfterEach
    void close() {
        storage.shutdown();
        scheduler.shutdown();
    }

    // ----------------------------------------------------------------------
    // Fixtures
    // ----------------------------------------------------------------------

    private long sanction(final String staff, final String issuedBy) {
        return storage.persistSanction(
                SanctionRows.of("u", "MUTE").staff(staff).issuedBy(issuedBy).build(), List.of()).join();
    }

    private long appeal(final long banId) {
        return storage.fileAppeal(new AppealFiling(banId, "u", "Bob", PartyRole.SUBJECT, AppealGround.MERITS, "text",
                clock++)).join().appealId();
    }

    private static WebCommandSender sender(final String name) {
        return new WebCommandSender(null, name, node -> true);
    }

    /** A console sender that records the plain text of every component it is sent. */
    private static CommandSender console(final List<String> replies) {
        return (CommandSender) Proxy.newProxyInstance(ConsoleCommandSender.class.getClassLoader(),
                new Class<?>[]{ConsoleCommandSender.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getName", "toString":
                            return "CONSOLE";
                        case "sendMessage":
                            if (args != null && args.length == 1 && args[0] instanceof Component c) {
                                replies.add(PlainTextComponentSerializer.plainText().serialize(c));
                            }
                            return null;
                        case "hasPermission", "isPermissionSet", "isOp":
                            return Boolean.TRUE;
                        case "equals":
                            return proxy == args[0];
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        default:
                            return neutral(method.getReturnType());
                    }
                });
    }

    /** Returns the value a proxy may answer with for a return type it does not model. */
    private static Object neutral(final Class<?> type) {
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == double.class) {
            return 0.0d;
        }
        return null;
    }

    private String text(final MessageKey key, final Arg... args) {
        return messages.plain((String) null, key, args);
    }

    private AppealView stored(final long appealId) {
        return storage.findAppeal(appealId).join();
    }

    private int appealable(final long banId) {
        return storage.findSanction(banId).join().appealable();
    }

    private List<AuditRow> closures() {
        return storage.listAuditByAction("APPEAL_CLOSE", 10, 0).join();
    }

    // ----------------------------------------------------------------------
    // Pending guard
    // ----------------------------------------------------------------------

    @Test
    void unknownAppealIsReported() {
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, 404L, true, null).join();
        assertEquals(List.of(text(MessageKey.APPEAL_NOT_FOUND, Arg.n("id", 404L))), rev.replies());
        assertTrue(lift.lifted.isEmpty());
    }

    @Test
    void decidedAppealIsNotDecidedTwice() {
        final long a = appeal(sanction("mod", "mod"));
        decision.decide(sender("Rev"), a, false, null).join();

        final WebCommandSender late = sender("Late");
        decision.decide(late, a, true, null).join();
        assertEquals(List.of(text(MessageKey.APPEAL_ALREADY_DECIDED, Arg.n("id", a))), late.replies());
        assertEquals("DENIED", stored(a).status());
        assertEquals("Rev", stored(a).reviewer());
        assertTrue(lift.lifted.isEmpty());
    }

    // ----------------------------------------------------------------------
    // Recusals
    // ----------------------------------------------------------------------

    @Test
    void issuerIsRecusedFromEitherVerdict() {
        final long a = appeal(sanction("SYSTEM", "Ann"));
        final WebCommandSender ann = sender("Ann");
        decision.decide(ann, a, true, null).join();
        decision.decide(ann, a, false, null).join();

        final String refusal = text(MessageKey.APPEAL_RECUSED, Arg.n("id", a));
        assertEquals(List.of(refusal, refusal), ann.replies());
        assertEquals("PENDING", stored(a).status());
        // The recusal is decided before the lift gates are consulted.
        assertEquals(0, lift.gated.get());
    }

    @Test
    void appellantIsRecusedFromEitherVerdict() {
        final long a = appeal(sanction("mod", "mod"));
        // The appeal is submitted as "Bob"; the name compares without regard to case.
        final WebCommandSender bob = sender("bob");
        decision.decide(bob, a, true, null).join();
        decision.decide(bob, a, false, null).join();

        final String refusal = text(MessageKey.APPEAL_RECUSED_SUBJECT, Arg.n("id", a));
        assertEquals(List.of(refusal, refusal), bob.replies());
        assertEquals("PENDING", stored(a).status());
        assertEquals(0, lift.gated.get());
    }

    @Test
    void attributedNameDoesNotCarryTheRecusal() {
        final long a = appeal(sanction("Junior", "Ann"));
        decision.decide(sender("Junior"), a, false, null).join();
        assertEquals("DENIED", stored(a).status());
        assertEquals("Junior", stored(a).reviewer());
    }

    @Test
    void rowWithoutAnIssuerRecusesTheAttributedStaff() {
        final long a = appeal(sanction("Ann", ""));
        final WebCommandSender ann = sender("Ann");
        decision.decide(ann, a, false, null).join();
        assertEquals(List.of(text(MessageKey.APPEAL_RECUSED, Arg.n("id", a))), ann.replies());
        assertEquals("PENDING", stored(a).status());
    }

    @Test
    void earlierReviewerOfTheRoundIsRecused() {
        limits = new AppealConfig(3, 0L);
        final long ban = sanction("mod", "mod");
        final long first = appeal(ban);
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, first, false, null).join();

        final long second = appeal(ban);
        decision.decide(rev, second, false, null).join();
        assertEquals(text(MessageKey.APPEAL_RECUSED_REVIEWER, Arg.n("id", second)), rev.replies().get(1));
        assertEquals("PENDING", stored(second).status());

        decision.decide(sender("Other"), second, false, null).join();
        assertEquals("Other", stored(second).reviewer());
    }

    @Test
    void consoleIsExemptFromBothRecusals() {
        limits = new AppealConfig(3, 0L);
        final CommandSender console = console(new CopyOnWriteArrayList<>());
        final long ban = sanction("SYSTEM", "CONSOLE");

        final long first = appeal(ban);
        decision.decide(console, first, false, null).join();
        assertEquals("DENIED", stored(first).status());

        final long second = appeal(ban);
        decision.decide(console, second, true, null).join();
        assertEquals("ACCEPTED", stored(second).status());
        assertEquals(List.of(new Lifted("CONSOLE", ban, LiftKind.VACATE, text(MessageKey.APPEAL_LIFT_REASON))),
                lift.lifted);
    }

    // ----------------------------------------------------------------------
    // Acceptance
    // ----------------------------------------------------------------------

    @Test
    void refusedGateLeavesTheAppealPending() {
        lift.admits = false;
        final long a = appeal(sanction("mod", "mod"));
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, true, null).join();

        assertEquals(1, lift.gated.get());
        assertEquals("PENDING", stored(a).status());
        assertTrue(lift.lifted.isEmpty());
        // The refusal is reported by the gate itself; the decision path adds nothing.
        assertTrue(rev.replies().isEmpty());
    }

    @Test
    void acceptanceVacatesWithTheVerdictAsReason() {
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, true, "  wrong player ").join();

        final AppealView view = stored(a);
        assertEquals("ACCEPTED", view.status());
        assertEquals("wrong player", view.verdict());
        assertEquals("Rev", view.reviewer());
        assertTrue(view.decidedAt() > 0L);
        assertEquals(List.of(new Lifted("Rev", ban, LiftKind.VACATE, "wrong player")), lift.lifted);
        assertEquals(List.of(text(MessageKey.APPEAL_ACCEPTED, Arg.n("id", a))), rev.replies());
        assertEquals(1, appealable(ban));
    }

    @Test
    void blankReasonIsAbsentAndTheLiftTakesTheDefaultOne() {
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        decision.decide(sender("Rev"), a, true, "   ").join();

        assertNull(stored(a).verdict());
        assertEquals(List.of(new Lifted("Rev", ban, LiftKind.VACATE, text(MessageKey.APPEAL_LIFT_REASON))),
                lift.lifted);
    }

    @Test
    void liftedSanctionIsNotGated() {
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        storage.liftSanction(ban, "mod", 3_000L, null, LiftKind.PARDON.code(), 0L).join();
        lift.admits = false;

        decision.decide(sender("Rev"), a, true, null).join();
        assertEquals(0, lift.gated.get());
        assertEquals("ACCEPTED", stored(a).status());
        // The lift path is still invoked; it reports that the sanction is already lifted.
        assertEquals(1, lift.lifted.size());
    }

    @Test
    void closingFlagIsIgnoredForAnAcceptance() {
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        decision.decide(sender("Rev"), a, true, true, null).join();

        assertEquals("ACCEPTED", stored(a).status());
        assertEquals(1, appealable(ban));
        assertTrue(closures().isEmpty());
    }

    // ----------------------------------------------------------------------
    // Denial
    // ----------------------------------------------------------------------

    @Test
    void denialIsNotGatedAndLiftsNothing() {
        lift.admits = false;
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, false, "no ground").join();

        assertEquals("DENIED", stored(a).status());
        assertEquals("no ground", stored(a).verdict());
        assertEquals(0, lift.gated.get());
        assertTrue(lift.lifted.isEmpty());
        assertEquals(List.of(text(MessageKey.APPEAL_DENIED, Arg.n("id", a))), rev.replies());
        assertEquals(1, appealable(ban));
        assertTrue(closures().isEmpty());
    }

    @Test
    void lastDenialOfTheRoundClosesTheSanction() {
        limits = new AppealConfig(1, 0L);
        final WebCommandSender bob = sender("Bob");
        online.put("Bob", bob);
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, false, null).join();

        final String closed = text(MessageKey.APPEAL_FINAL, Arg.n("id", ban));
        assertEquals(List.of(text(MessageKey.APPEAL_DENIED, Arg.n("id", a)), closed), rev.replies());
        assertEquals(0, appealable(ban));

        final List<AuditRow> audit = closures();
        assertEquals(1, audit.size());
        assertEquals(ban, audit.get(0).banId().longValue());
        assertEquals("Rev", audit.get(0).actor());
        assertEquals("appeal limit reached", audit.get(0).detail());

        // The connected appellant is told the verdict and that it closed the sanction.
        assertEquals(List.of(text(MessageKey.APPEAL_DECIDED_SUBJECT, Arg.n("appeal", a),
                Arg.key("verdict", MessageKey.APPEAL_STATUS_DENIED), Arg.s("reason", "-")), closed), bob.replies());
    }

    @Test
    void finalDenialClosesBeforeTheLimit() {
        limits = new AppealConfig(5, 0L);
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, false, true, "abuse of process").join();

        assertEquals(0, appealable(ban));
        assertEquals(text(MessageKey.APPEAL_FINAL, Arg.n("id", ban)), rev.replies().get(1));
        assertEquals("final denial", closures().get(0).detail());
    }

    // ----------------------------------------------------------------------
    // Reopening
    // ----------------------------------------------------------------------

    @Test
    void staffWhoEnteredTheCaseIsRecused() {
        final long ban = sanction("mod", "mod");
        final long a = appeal(ban);
        final WebCommandSender eve = sender("Eve");
        assertEquals(a, decision.contest(eve, ban, AppealGround.MERITS, " too light ").join().longValue());
        decision.decide(eve, a, false, null).join();

        assertEquals(List.of(text(MessageKey.APPEAL_JOINED, Arg.n("id", ban), Arg.n("appeal", a)),
                text(MessageKey.APPEAL_RECUSED_PARTY, Arg.n("id", a))), eve.replies());
        assertEquals("PENDING", stored(a).status());
        assertEquals("too light", storage.listParties(a).join().get(1).text());
    }

    @Test
    void denialOfACaseTheSubjectDidNotFileClosesNothing() {
        limits = new AppealConfig(1, 0L);
        final long ban = sanction("mod", "mod");
        final WebCommandSender eve = sender("Eve");
        final long a = decision.contest(eve, ban, AppealGround.ULTRA_VIRES, "issued against an order").join();
        assertEquals(text(MessageKey.APPEAL_SUBMITTED, Arg.n("id", ban), Arg.n("appeal", a)), eve.replies().get(0));

        // Neither the limit of one nor the final flag closes the sanction: no claim of the subject was decided.
        decision.decide(sender("Rev"), a, false, true, null).join();
        assertEquals("DENIED", stored(a).status());
        assertEquals(1, appealable(ban));
        assertTrue(closures().isEmpty());
    }

    @Test
    void unconfirmedHoldAdmitsNoFinalDenialAndStaysAppealable() {
        limits = new AppealConfig(1, 0L);
        final long ban = storage.persistSanction(
                SanctionRows.of("u", "QUARANTINE").provisional().build(), List.of()).join();
        final long a = storage.fileAppeal(new AppealFiling(ban, "u", "Bob", PartyRole.SUBJECT,
                AppealGround.ULTRA_VIRES, "text", clock++)).join().appealId();
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, a, false, true, null).join();
        assertEquals(List.of(text(MessageKey.APPEAL_FINAL_PROVISIONAL, Arg.n("id", ban))), rev.replies());
        assertEquals("PENDING", stored(a).status());

        decision.decide(rev, a, false, null).join();
        assertEquals("DENIED", stored(a).status());
        assertEquals(1, appealable(ban));
        assertTrue(closures().isEmpty());
    }

    @Test
    void staffClaimIsRefusedOnTheMeritsOfAHoldAndToTheSubject() {
        final long hold = storage.persistSanction(
                SanctionRows.of("u", "QUARANTINE").provisional().build(), List.of()).join();
        final WebCommandSender eve = sender("Eve");
        assertEquals(0L, decision.contest(eve, hold, AppealGround.MERITS, "x").join().longValue());
        assertEquals(List.of(text(MessageKey.APPEAL_PROVISIONAL, Arg.n("id", hold))), eve.replies());

        // The fixture records the subject under the name "name"; a sender without an account is matched by it.
        final long ban = sanction("mod", "mod");
        final WebCommandSender subject = sender("Name");
        assertEquals(0L, decision.contest(subject, ban, AppealGround.ULTRA_VIRES, "x").join().longValue());
        assertEquals(List.of(text(MessageKey.ERROR_OWN_SANCTION, Arg.n("id", ban))), subject.replies());
        assertEquals(0L, storage.pendingAppeal(ban).join().longValue());
    }

    @Test
    void reopenReportsAnUnknownOrLiftedSanction() {
        final WebCommandSender admin = sender("Admin");
        decision.reopen(admin, 404L, null).join();

        final long ban = sanction("mod", "mod");
        storage.liftSanction(ban, "mod", 3_000L, null, LiftKind.VACATE.code(), 0L).join();
        decision.reopen(admin, ban, null).join();

        assertEquals(List.of(text(MessageKey.LIFT_NOT_FOUND, Arg.n("id", 404L)),
                text(MessageKey.LIFT_ALREADY, Arg.n("id", ban))), admin.replies());
    }

    @Test
    void subjectDoesNotReopenTheirOwnSanction() {
        limits = new AppealConfig(1, 0L);
        final long ban = sanction("mod", "mod");
        decision.decide(sender("Rev"), appeal(ban), false, null).join();

        // The fixture records the subject under the name "name"; a sender without an account is matched by it, without regard to case.
        final WebCommandSender subject = sender("Name");
        decision.reopen(subject, ban, null).join();
        assertEquals(List.of(text(MessageKey.ERROR_OWN_SANCTION, Arg.n("id", ban))), subject.replies());
        assertEquals(0, appealable(ban));
        assertTrue(storage.listAuditByAction("APPEAL_REOPEN", 10, 0).join().isEmpty());
    }

    @Test
    void reopenOpensAClosedSanctionAndStartsANewRound() {
        limits = new AppealConfig(1, 0L);
        final long ban = sanction("mod", "mod");
        decision.decide(sender("Rev"), appeal(ban), false, null).join();
        assertEquals(0, appealable(ban));

        final WebCommandSender admin = sender("Admin");
        decision.reopen(admin, ban, " new facts ").join();
        assertEquals(1, appealable(ban));
        assertTrue(storage.appealRound(ban).join().isEmpty());
        assertEquals(List.of(text(MessageKey.APPEAL_REOPENED, Arg.n("id", ban))), admin.replies());
        assertEquals("new facts", storage.listAuditByAction("APPEAL_REOPEN", 10, 0).join().get(0).detail());
    }

    @Test
    void reviewerOfAnEarlierRoundMayDecideAfterReopening() {
        limits = new AppealConfig(1, 0L);
        final long ban = sanction("mod", "mod");
        final WebCommandSender rev = sender("Rev");
        decision.decide(rev, appeal(ban), false, null).join();
        decision.reopen(sender("Admin"), ban, null).join();

        // The round restarts at the reopening time, so the next appeal is stamped after it.
        final long again = storage.fileAppeal(new AppealFiling(ban, "u", "Bob", PartyRole.SUBJECT,
                AppealGround.MERITS, "again", System.currentTimeMillis() + 1_000L)).join().appealId();
        decision.decide(rev, again, false, null).join();
        assertEquals("DENIED", stored(again).status());
        assertEquals("Rev", stored(again).reviewer());
    }
}