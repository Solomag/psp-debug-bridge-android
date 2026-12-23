package io.github.solomag.pspdb.proto;

import static org.junit.Assert.*;

import org.junit.Test;

public class PadStateTest {
    private static final long MS = 1_000_000L;
    private final PadState p = new PadState();

    private int sent(long ms) {
        PadState.Command c = p.next(ms * MS, 100);
        return c == null ? -1 : c.buttons;
    }

    @Test public void nothingToSayAtFirst() {
        assertEquals(-1, sent(0));
    }

    @Test public void pressHoldRelease() {
        p.buttons(PadState.UP);
        assertEquals(PadState.UP, sent(0));
        assertEquals(-1, sent(100));
        assertEquals("refreshed before the PSP lets go", PadState.UP, sent(601));
        p.buttons(0);
        assertEquals(0, sent(650));
        assertEquals(-1, sent(9000));
    }

    @Test public void aTapBetweenTwoPicturesCounts() {
        p.buttons(PadState.CROSS);
        p.buttons(0);
        assertEquals(PadState.CROSS, sent(0));
        assertEquals(0, sent(100));
        assertEquals(-1, sent(200));
    }

    @Test public void aSecondPressIsSeenAsSecond() {
        p.buttons(PadState.CROSS);
        assertEquals(PadState.CROSS, sent(0));
        p.buttons(0);
        p.buttons(PadState.CROSS);
        assertEquals("the gap", 0, sent(100));
        assertEquals(PadState.CROSS, sent(200));
        p.buttons(0);
        assertEquals(0, sent(300));
    }

    @Test public void deadlineFollowsSlowPictures() {
        p.buttons(1);
        assertEquals(1500, p.next(0, 100).holdMs);
        p.buttons(3);
        assertEquals(4000, p.next(0, 1000).holdMs);
        p.buttons(1);
        assertEquals(5000, p.next(0, 9000).holdMs);
        p.buttons(0);
        assertEquals(0, p.next(0, 100).holdMs);
    }

    @Test public void stick() {
        p.stick(-1, 1);
        assertEquals(255 << 8 | 1 << 16, p.next(0, 100).stick);
        p.stick(0, 0);
        PadState.Command c = p.next(MS, 100);
        assertEquals(0, c.stick);
        assertEquals(0, c.holdMs);
        assertEquals(-1, sent(2));
    }

    @Test public void resetForgetsEverything() {
        p.buttons(PadState.L);
        p.pressHome();
        p.stick(1, 0);
        sent(0);
        p.reset();
        assertFalse(p.takeHome());
        assertEquals(-1, sent(5000));
    }
}
