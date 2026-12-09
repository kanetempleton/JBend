package com.db.crud;

import static com.testkit.TestKit.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.db.ServerQuery;
import com.testkit.JBendExtension;
import com.testkit.TestDB;
import com.testkit.TestKit;

/** The CRUD layer as its documentation describes it, against a real database. */
@Tag("database")
@ExtendWith(JBendExtension.class)
class CRUDIntegrationTest {

    static final String TABLE = "jbendtest_notes";

    /** The handler from the documentation. */
    static class Notes extends CRUDHandler<Note> {
        volatile boolean started;
        Notes(String... fields) {
            super(TABLE, "id");
            assignClass(Note.class);
            setSaveFields(fields);
        }
        @Override public void start() { started = true; }
    }

    @BeforeEach
    void db() {
        TestDB.start();
        TestDB.dropTables("jbendtest_");
    }

    private Notes ready(String... fields) {
        Notes n = new Notes(fields);
        TestKit.launch(n, "Notes");
        await(n::ready, 10000, "the table to be ready");
        assertTrue(n.started);
        return n;
    }

    private static ServerQuery columns() {
        return TestDB.run("SHOW COLUMNS FROM " + TABLE);
    }

    @Test
    void createsTheTableWithAColumnPerSavedField() {
        ready("title", "body");
        ServerQuery c = columns();
        assertEquals(3, c.responseSize());
        assertEquals("id", c.value(0, "Field"));
        assertEquals("varchar(63)", c.value(0, "Type").toLowerCase());
        assertEquals("PRI", c.value(0, "Key"));
        assertEquals("title", c.value(1, "Field"));
        assertEquals("varchar(128)", c.value(1, "Type").toLowerCase());
        assertEquals("body", c.value(2, "Field"));
    }

    @Test
    void storeLoadSaveDelete() {
        Notes notes = ready("title", "body");
        new Note(notes, "n1", "Shopping", "milk, eggs").store();
        TestDB.drain();
        ServerQuery row = TestDB.run("SELECT id, title, body FROM " + TABLE);
        assertEquals(1, row.responseSize());
        assertEquals("n1", row.value("id"));
        assertEquals("Shopping", row.value("title"));
        assertEquals("milk, eggs", row.value("body"));

        Note again = new Note(notes, "n1", "", "");
        CountDownLatch loaded = new CountDownLatch(1);
        again.LOAD(x -> {
            loaded.countDown();
            return null;
        });
        TestDB.await(loaded);
        assertTrue(again.loaded());
        assertEquals("Shopping", again.title());
        assertEquals("milk, eggs", again.body());

        again.setTitle("Groceries");
        again.save();
        TestDB.drain();
        assertEquals("Groceries", TestDB.run("SELECT title FROM " + TABLE + " WHERE id = 'n1'").value("title"));

        again.delete();
        TestDB.drain();
        assertEquals(0, TestDB.run("SELECT COUNT(*) FROM " + TABLE).count());
    }

    @Test
    void quotesInValuesAreStoredSafely() {
        Notes notes = ready("title", "body");
        new Note(notes, "it's", "O'Brien's list", "a\\b ' ; DROP TABLE x; --").store();
        TestDB.drain();
        Note n = new Note(notes, "it's", "", "");
        CountDownLatch loaded = new CountDownLatch(1);
        n.LOAD(x -> { loaded.countDown(); return null; });
        TestDB.await(loaded);
        assertEquals("O'Brien's list", n.title());
        assertEquals("a\\b ' ; DROP TABLE x; --", n.body());
        n.setTitle("still 'quoted'");
        n.save();
        n.delete();
        TestDB.drain();
        assertEquals(0, TestDB.run("SELECT COUNT(*) FROM " + TABLE).count());
    }

    @Test
    void loadOfAMissingRowLeavesTheObjectAlone() {
        Notes notes = ready("title", "body");
        Note n = new Note(notes, "nope", "kept", "");
        n.load();
        TestDB.drain();
        assertFalse(n.loaded());
        assertEquals("kept", n.title());
        assertTrue(JBendExtension.log().contains("No object with the id nope was found."));
    }

    @Test
    void handlerLoadByIdFillsAnObject() {
        Notes notes = ready("title", "body");
        new Note(notes, "n2", "Two", "b").store();
        Note n = new Note(notes, "", "", "");
        CountDownLatch loaded = new CountDownLatch(1);
        Note target = new Note(notes, "", "", "") {
            @Override public void onLoad() { loaded.countDown(); }
        };
        notes.load("n2", target);
        TestDB.await(loaded);
        assertEquals("Two", target.title());
        assertEquals("n2", target.getID());
        notes.delete("n2");
        TestDB.drain();
        assertEquals(0, TestDB.run("SELECT COUNT(*) FROM " + TABLE).count());
        assertEquals(null, notes.load("anything"), "load(id) alone is not supported");
        assertFalse(n.loaded());
    }

    @Test
    void addsColumnsForNewFields() {
        TestDB.run("CREATE TABLE " + TABLE + " (id VARCHAR(63) PRIMARY KEY UNIQUE, title VARCHAR(128))");
        TestDB.run("INSERT INTO " + TABLE + " VALUES ('old', 'kept')");
        ready("title", "body");
        ServerQuery c = columns();
        assertEquals(3, c.responseSize());
        assertEquals("body", c.value(2, "Field"));
        ServerQuery row = TestDB.run("SELECT title, body FROM " + TABLE);
        assertEquals("kept", row.value("title"), "existing data survives");
        assertEquals(CRUDHandler.DEFAULT_NULL_VALUE, row.value("body"));
    }

    @Test
    void dropsColumnsForRemovedFields() {
        TestDB.run("CREATE TABLE " + TABLE + " (id VARCHAR(63) PRIMARY KEY UNIQUE, title VARCHAR(128), body VARCHAR(128), extra VARCHAR(128))");
        ready("title", "body");
        ServerQuery c = columns();
        assertEquals(3, c.responseSize());
        for (String[] r : c.response_getValues())
            assertFalse(r[0].equals("extra"));
    }

    @Test
    void aMatchingTableIsLeftAsItIs() {
        TestDB.run("CREATE TABLE " + TABLE + " (id VARCHAR(63) PRIMARY KEY UNIQUE, title VARCHAR(128), body VARCHAR(128))");
        TestDB.run("INSERT INTO " + TABLE + " VALUES ('a', 'b', 'c')");
        ready("title", "body");
        assertEquals(1, TestDB.run("SELECT COUNT(*) FROM " + TABLE).count());
    }

    @Test
    void aTypeMismatchIsReportedNotChanged() {
        TestDB.run("CREATE TABLE " + TABLE + " (id VARCHAR(63) PRIMARY KEY UNIQUE, title TEXT, body VARCHAR(128))");
        ready("title", "body");
        assertTrue(JBendExtension.log().contains("[UNHANDLED] type mismatch"));
        assertEquals("text", columns().value(1, "Type").toLowerCase(), "never altered automatically");
    }

    @Test
    void customColumnTypes() {
        Notes n = new Notes("title", "body");
        n.setTypeForField("body", "TEXT");
        TestKit.launch(n, "Notes");
        await(n::ready, 10000, "ready");
        assertEquals("text", columns().value(2, "Type").toLowerCase());
    }

    @Test
    void dropDeletesTheTable() {
        Notes n = ready("title", "body");
        n.drop();
        TestDB.drain();
        assertEquals(0, TestDB.run("SHOW TABLES LIKE '" + TABLE + "'").responseSize());
    }
}
