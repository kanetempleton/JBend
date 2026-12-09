package com.util;

import static com.testkit.TestKit.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.Main;
import com.db.RecordingDatabase;
import com.testkit.JBendExtension;

@ExtendWith(JBendExtension.class)
class CareTakerTest {

    @Test
    void reportsVitalSignsEachInterval() {
        CareTaker c = new CareTaker(10); // raised to the one-second minimum
        Main.launcher.loadThread(c, "CareTaker");
        Main.launcher.startThreads();
        await(() -> JBendExtension.log().contains("[CareTaker] up "), 4000, "a check-in");
        String log = JBendExtension.log();
        assertTrue(log.contains("Checking in every 1s."), log);
        assertTrue(log.contains("0 connections"), log);
        assertTrue(log.contains("MB heap"), log);
    }

    @Test
    void keepsTheDatabaseConnectionAlive() {
        RecordingDatabase db = RecordingDatabase.install();
        CareTaker c = new CareTaker(1000);
        Main.launcher.loadThread(c, "CareTaker");
        Main.launcher.startThreads();
        await(() -> !db.queries.isEmpty(), 4000, "a keep-alive query");
        assertEquals("SELECT 1", db.queries.get(0).contents());
        db.fail("gone away");
        assertTrue(JBendExtension.log().contains("[CareTaker] Database check failed: gone away"));
        await(() -> JBendExtension.log().contains("queries (0 failed)"), 4000, "the database figures in the report");
        c.serverAction(null);
    }
}
