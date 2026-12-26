package org.synergyst.minutiae.execute;

import org.junit.jupiter.api.Test;
import org.synergyst.minutiae.storage.SanctionView;
import org.synergyst.minutiae.web.WebCommandSender;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks whose sanction a lift treats as foreign. Only admitting gates are exercised through the instance: a refusal is reported on the main thread, which needs a server.
 */
final class SanctionLiftGateTest {

    private static SanctionView view(final String staff, final String issuedBy) {
        return new SanctionView(1L, "u", null, "P.2.1", "reason", 1_000L, 0L, staff, "MUTE", 1, 0, 0, 0L, 0L, null,
                1, 0L, 0, issuedBy, 0L, 0L, null, 0);
    }

    private static SanctionLift lift() {
        return new SanctionLift(null, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void ownershipFollowsTheIssuingSender() {
        // Ann issued under the name of Junior: the sanction is hers, not his.
        assertFalse(SanctionLift.foreignTo(view("Junior", "Ann"), "Ann"));
        assertTrue(SanctionLift.foreignTo(view("Junior", "Ann"), "Junior"));
        // A row recorded without an issuer belongs to its attributed staff name.
        assertFalse(SanctionLift.foreignTo(view("Ann", ""), "Ann"));
        assertTrue(SanctionLift.foreignTo(view("Ann", ""), "Eve"));
    }

    @Test
    void senderWithoutAnAccountIsMatchedByName() {
        final SanctionView view = view("mod", "mod");
        assertTrue(SanctionLift.ownSanction(new WebCommandSender(null, "bob", node -> true), view, "Bob"));
        assertFalse(SanctionLift.ownSanction(new WebCommandSender(null, "Eve", node -> true), view, "Bob"));
        // Without a known subject name nothing identifies such a sender as the subject.
        assertFalse(SanctionLift.ownSanction(new WebCommandSender(null, "Bob", node -> true), view, null));
    }

    @Test
    void issuerPassesTheGateWithoutTheForeignGrant() {
        assertTrue(lift().gate(new WebCommandSender(null, "Ann", node -> false), view("Junior", "Ann")));
    }

    @Test
    void foreignGrantAdmitsAnotherSender() {
        assertTrue(lift().gate(new WebCommandSender(null, "Eve", SanctionLift.PERMISSION_FOREIGN::equals),
                view("Junior", "Ann")));
    }
}