package com.aman.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.time.LocalDate;

/**
 * The "is it really running?" rule. A persisted flag alone cannot prove the VPN
 * is alive: a process kill or a reboot skips onDestroy, and a wall-clock
 * heartbeat can still look fresh right after a reboot. Being wrong here shows a
 * green "protected" screen over an unprotected phone, which is the worst failure
 * this app can have.
 */
public class StreakTest {
    private static final long NOW = 10_000_000L;                  // elapsedRealtime, ms since boot
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 25);

    private static Streak.State at(boolean pref, boolean alive, long heartbeat, String since) {
        return Streak.compute(pref, alive, heartbeat, NOW, since, TODAY);
    }

    @Test public void firstDayIsOne() {
        Streak.State s = at(true, true, NOW, "2026-11-25");
        assertTrue(s.alive);
        assertEquals(1, s.days);
    }

    @Test public void countsCalendarDays() {
        assertEquals(5, at(true, true, NOW, "2026-11-21").days);
        assertEquals(31, at(true, true, NOW, "2026-10-26").days);
    }

    @Test public void processKillJustBeforeOpeningReadsAsDead() {
        Streak.State s = at(true, false, NOW - 5_000, "2026-11-21");
        assertFalse("a restarted process must not show a stale green screen", s.alive);
        assertEquals(0, s.days);
    }

    @Test public void rebootInsideTheHeartbeatWindowReadsAsDead() {
        assertFalse(at(true, false, NOW, "2026-11-21").alive);
    }

    @Test public void heartbeatFromAPreviousBootReadsAsDead() {
        assertFalse(at(true, true, 900_000_000L, "2026-11-21").alive);
    }

    @Test public void wedgedServiceThreadReadsAsDead() {
        assertFalse(at(true, true, NOW - 600_000, "2026-11-21").alive);
    }

    @Test public void heartbeatBoundary() {
        assertTrue(at(true, true, NOW - 120_000, "2026-11-25").alive);
        assertFalse(at(true, true, NOW - 120_001, "2026-11-25").alive);
    }

    @Test public void pausedIsZero() {
        assertEquals(0, at(false, false, NOW, "2026-11-25").days);
        assertFalse(at(false, false, NOW, "2026-11-25").alive);
    }

    @Test public void restartAfterPauseStartsAtOne() {
        assertEquals(1, at(true, true, NOW, "2026-11-25").days);
    }

    @Test public void missingOrCorruptStartDateIsZero() {
        assertEquals(0, at(true, true, NOW, null).days);
        assertEquals(0, at(true, true, NOW, "not-a-date").days);
        assertEquals(0, at(true, true, NOW, "").days);
    }

    @Test public void futureStartDateNeverGoesNegative() {
        Streak.State s = at(true, true, NOW, "2026-11-26");
        assertTrue(s.alive);
        assertEquals(1, s.days);
    }

    @Test public void failedStartReadsAsZero() {
        assertEquals(0, Streak.compute(false, false, 0, NOW, null, TODAY).days);
    }
}
