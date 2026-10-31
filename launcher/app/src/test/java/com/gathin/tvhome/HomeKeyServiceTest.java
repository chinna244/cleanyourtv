package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The Fire OS log line that means the remote's Home was pressed, as logcat -v epoch -v uid prints it. */
public class HomeKeyServiceTest {

    private static final String START = " I ActivityTaskManager: START u0 {act=android.intent.action.MAIN "
            + "cat=[android.intent.category.HOME] flg=0x10000100 cmp=com.amazon.tv.launcher/.ui.HomeActivity_vNext "
            + "(has extras)} from uid ";
    private static final long SINCE = 1793413800_000L;

    @Test
    public void systemLineIsAHomePress() {
        assertTrue(HomeKeyService.isHomePress("         1793413887.547  1000  1056  2856" + START + "0", SINCE));
        assertTrue(HomeKeyService.isHomePress("1793413887.547 system 1056 2856" + START + "1000", SINCE));
    }

    @Test
    public void lineWrittenByAnotherAppIsNot() {
        assertFalse(HomeKeyService.isHomePress("1793413957.533 shell  7568  7568" + START + "1000", SINCE));
        assertFalse(HomeKeyService.isHomePress("1793413957.533 u0_a123  7568  7568" + START + "1000", SINCE));
        assertFalse(HomeKeyService.isHomePress("1793413957.533 10123  7568  7568" + START + "0", SINCE));
    }

    @Test
    public void appOrOldLineIsNot() {
        // Started by a tile or app (its own uid), or replayed from before the watch began.
        assertFalse(HomeKeyService.isHomePress("1793413887.547  1000  1056  2856" + START + "10239", SINCE));
        assertFalse(HomeKeyService.isHomePress("1793413700.000  1000  1056  2856" + START + "0", SINCE));
        // Without the uid column the writer is unknown.
        assertFalse(HomeKeyService.isHomePress("1793413887.547  1056  2856" + START + "0", SINCE));
    }
}
