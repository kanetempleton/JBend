package com.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.testkit.JBendExtension;

@ExtendWith(JBendExtension.class)
class ConnectionManagerTest {

    @Test
    void countsConnectionsPerAddress() {
        ConnectionManager m = new ConnectionManager("Web");
        assertEquals(1, m.recordConnectionAttempt("1.1.1.1"));
        assertEquals(2, m.recordConnectionAttempt("1.1.1.1"));
        assertEquals(1, m.recordConnectionAttempt("2.2.2.2"));
    }

    @Test
    void aFloodIsRefusedForFiveMinutes() {
        ConnectionManager m = new ConnectionManager();
        for (int i = 1; i <= ConnectionManager.MAX_PER_WINDOW; i++)
            assertEquals(i, m.recordConnectionAttempt("6.6.6.6"));
        assertEquals(-1, m.recordConnectionAttempt("6.6.6.6"));
        assertTrue(m.isRefused("6.6.6.6"));
        assertEquals(-1, m.recordConnectionAttempt("6.6.6.6"), "still refused");
        assertEquals(1, m.recordConnectionAttempt("7.7.7.7"), "others are unaffected");
        assertFalse(m.isRefused("7.7.7.7"));
        assertFalse(m.isRefused("8.8.8.8"));
        assertTrue(JBendExtension.log().contains("[Server] Too many connections from 6.6.6.6; refusing it for 5 minutes."));
    }

    @Test
    void forgiveLiftsARefusal() {
        ConnectionManager m = new ConnectionManager();
        for (int i = 0; i <= ConnectionManager.MAX_PER_WINDOW; i++)
            m.recordConnectionAttempt("6.6.6.6");
        m.forgive("6.6.6.6");
        assertFalse(m.isRefused("6.6.6.6"));
        assertEquals(1, m.recordConnectionAttempt("6.6.6.6"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, long[]> seen(ConnectionManager m) throws Exception {
        Field f = ConnectionManager.class.getDeclaredField("seen");
        f.setAccessible(true);
        return (Map<String, long[]>) f.get(m);
    }

    @Test
    void theWindowStartsAgainAfterTenSeconds() throws Exception {
        ConnectionManager m = new ConnectionManager();
        for (int i = 0; i < 100; i++)
            m.recordConnectionAttempt("3.3.3.3");
        seen(m).get("3.3.3.3")[1] -= ConnectionManager.WINDOW_MS + 1; // pretend the window began long ago
        assertEquals(1, m.recordConnectionAttempt("3.3.3.3"));
    }

    @Test
    void aRefusalEndsAfterItsTime() throws Exception {
        ConnectionManager m = new ConnectionManager();
        for (int i = 0; i <= ConnectionManager.MAX_PER_WINDOW; i++)
            m.recordConnectionAttempt("4.4.4.4");
        long[] s = seen(m).get("4.4.4.4");
        s[2] = System.currentTimeMillis() - 1;
        s[1] -= ConnectionManager.WINDOW_MS + 1;
        assertFalse(m.isRefused("4.4.4.4"));
        assertEquals(1, m.recordConnectionAttempt("4.4.4.4"));
    }

    @Test
    void oldAddressesAreForgottenNowAndThen() throws Exception {
        ConnectionManager m = new ConnectionManager();
        m.recordConnectionAttempt("5.5.5.5");
        seen(m).get("5.5.5.5")[1] -= 60_000;
        Field sweep = ConnectionManager.class.getDeclaredField("lastSweep");
        sweep.setAccessible(true);
        sweep.setLong(m, 0);
        m.recordConnectionAttempt("9.9.9.9");
        assertFalse(seen(m).containsKey("5.5.5.5"));
    }
}
