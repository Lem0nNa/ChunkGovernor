package chunkgroups.execution.minecraft;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class RunTicketLedgerTest {
    private static final long CHUNK = 37;

    @Test
    void failedAddDoesNotAdvertiseRunningTicket() {
        RunTicketLedger ledger = new RunTicketLedger();
        ledger.run(CHUNK, ignored -> false);
        assertFalse(ledger.running().contains(CHUNK));
        assertTrue(ledger.needsRun(CHUNK));
        ledger.run(CHUNK, ignored -> true);
        assertFalse(ledger.needsRun(CHUNK));
    }

    @Test
    void failedReleaseRemainsRecordedUntilRetrySucceeds() {
        RunTicketLedger ledger = new RunTicketLedger();
        ledger.run(CHUNK, ignored -> true);
        ledger.release(CHUNK, ignored -> false);
        ledger.retryReleases(ignored -> false);
        assertTrue(ledger.running().contains(CHUNK));
        assertTrue(ledger.needsRun(CHUNK));
        ledger.retryReleases(ignored -> true);
        assertFalse(ledger.running().contains(CHUNK));
    }

    @Test
    void onlySuccessfulReacquisitionCancelsPendingRelease() {
        RunTicketLedger ledger = new RunTicketLedger();
        ledger.run(CHUNK, ignored -> true);
        ledger.release(CHUNK, ignored -> false);
        ledger.run(CHUNK, ignored -> false);
        assertTrue(ledger.needsRun(CHUNK));
        ledger.run(CHUNK, ignored -> true);
        ledger.retryReleases(ignored -> fail("reactivated ticket was removed"));
        assertTrue(ledger.running().contains(CHUNK));
        assertFalse(ledger.needsRun(CHUNK));
    }
}
