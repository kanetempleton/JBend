package com.db.crud;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.db.RecordingDatabase;
import com.testkit.JBendExtension;

/** What the CRUD handler works out from a class, and the SQL it sends. No database needed. */
@ExtendWith(JBendExtension.class)
class CRUDHandlerTest {

    /** A record with fields in a known order, some not saved. */
    public static class Ticket extends CRUDObject {
        private String owner = "kane";
        private int priority = 2;
        private String status = "open";
        private transient String scratch = "not saved";
        public Ticket(CRUDHandler h, String id) { super(h, id); }
    }

    private RecordingDatabase db;
    private CRUDHandler<Ticket> h;

    @BeforeEach
    void setUp() {
        db = RecordingDatabase.install();
        h = new CRUDHandler<>("tickets", "id");
        h.assignClass(Ticket.class);
        h.setSaveFields(new String[]{"owner", "status"});
    }

    @Test
    void savedFieldsGetTheDefaultTypeUnlessSet() {
        assertEquals(CRUDHandler.STANDARD_SQL_FIELD_TYPE, h.getSQLTypeForField("owner"));
        h.setTypeForField("status", "VARCHAR(16)");
        h.setTypeForField("status", "VARCHAR(20)");
        assertEquals("VARCHAR(20)", h.getSQLTypeForField("status"));
        assertEquals("VARCHAR(128)", h.getSQLTypeForField("anything"));
        assertArrayEquals(new String[]{"owner", "status"}, h.saveFields());
    }

    @Test
    void namesValuesAndTypesOfTheSavedFields() {
        h.setTypeForField("status", "TEXT");
        Ticket t = new Ticket(h, "t1");
        assertArrayEquals(new String[]{"id", "owner", "status"}, t.fieldNames());
        assertArrayEquals(new Object[]{"t1", "kane", "open"}, t.fieldValues(), "each value belongs to its own field");
        assertArrayEquals(new String[]{"VARCHAR(128)", "VARCHAR(128)", "TEXT"}, t.fieldTypes());
    }

    @Test
    void savedFieldsThatAreNotTheFirstDeclaredStillGetTheirOwnValues() {
        h.setSaveFields(new String[]{"status"});
        Ticket t = new Ticket(h, "t2");
        assertArrayEquals(new String[]{"id", "status"}, t.fieldNames());
        assertArrayEquals(new Object[]{"t2", "open"}, t.fieldValues());
    }

    @Test
    void tableStructureFromTheClass() {
        h.setTypeForField("status", "TEXT");
        assertEquals("(id VARCHAR(63), owner VARCHAR(128), status TEXT)", h.computeTableStructure());
        assertEquals("(id VARCHAR(63) PRIMARY KEY UNIQUE, owner VARCHAR(128), status TEXT)", h.computeTableDeclaration());
    }

    @Test
    void ignoreModeUsesEveryFieldButTheIgnoredOnes() {
        CRUDHandler<Ticket> all = new CRUDHandler<>("tickets", "id", true);
        all.assignClass(Ticket.class);
        all.setIgnoreFields(new String[]{"scratch"});
        assertTrue(all.ignoreMode());
        assertArrayEquals(new String[]{"scratch"}, all.ignoreFields());
        assertEquals("(id VARCHAR(63), owner VARCHAR(128), priority VARCHAR(128), status VARCHAR(128))", all.computeTableStructure());
        assertArrayEquals(new String[]{"owner", "priority", "status"}, all.fieldNames());
        all.setIgnoreMode(false);
        assertFalse(all.ignoreMode());
    }

    @Test
    void withoutAClassThereIsNoStructure() {
        CRUDHandler<Ticket> none = new CRUDHandler<>("x", "id");
        assertEquals("null", none.computeTableStructure());
        assertEquals("null", none.computeTableDeclaration());
        assertTrue(JBendExtension.log().contains("class type has not been assigned"));
    }

    @Test
    void structureStrings() {
        assertEquals("(id VARCHAR(63), a INT, b TEXT)", h.structure_string(new String[]{"id", "a", "b"}, new String[]{"x", "INT", "TEXT"}, true));
        assertEquals("(, a INT)", h.structure_string(new String[]{"a"}, new String[]{"INT"}, false));
        assertEquals("(id VARCHAR(63), owner VARCHAR(128))", h.structure_string(new String[]{"owner"}, true));
        assertArrayEquals(new String[]{"id", "a", "b"}, h.extractNamesFromStructure("(id VARCHAR(63), a INT, b TEXT)"));
        assertArrayEquals(new String[]{"VARCHAR(63)", "INT", "TEXT"}, h.extractTypesFromStructure("(id VARCHAR(63), a INT, b TEXT)"));
    }

    @Test
    void comparingStructures() {
        int[][] same = h.compare_structures("(id A, x B)", "(id a, x b)");
        assertEquals(0, same[0][0]);
        assertArrayEquals(new int[]{-1}, same[1], "no name differences");
        assertArrayEquals(new int[]{-1}, same[2], "types compare case-insensitively");

        assertEquals(1, h.compare_structures("(id A, x B, y C)", "(id A, x B)")[0][0], "the class has one more field");
        assertEquals(-2, h.compare_structures("(id A)", "(id A, x B, y C)")[0][0]);

        int[][] names = h.compare_structures("(id A, x B, y C)", "(id A, q B, z C)");
        assertArrayEquals(new int[]{2, 1}, names[1]);
        int[][] types = h.compare_structures("(id A, x B)", "(id A, x Z)");
        assertArrayEquals(new int[]{-1}, types[1]);
        assertArrayEquals(new int[]{1}, types[2]);
    }

    @Test
    void crudBeforeTheTableIsReadyIsRefused() {
        assertFalse(h.ready());
        new Ticket(h, "t1").store();
        assertTrue(db.queries.isEmpty());
        assertTrue(JBendExtension.log().contains("before table tickets was initialized"));
    }

    @Test
    void startupWhenTheTableIsMissing() {
        h.run();
        assertEquals("SHOW TABLES LIKE 'tickets';", db.lastSql());
        db.answer(new String[]{"Tables"});
        assertEquals("CREATE TABLE IF NOT EXISTS tickets(id VARCHAR(63) PRIMARY KEY UNIQUE, owner VARCHAR(128), status VARCHAR(128));", db.lastSql());
        int before = com.Launcher.stage;
        db.changed(0);
        assertTrue(h.ready());
        assertTrue(com.Launcher.stage > before, "the launcher is told the table is ready"); // other threads may move it too
        assertTrue(JBendExtension.log().contains("Created database table: tickets"));
    }

    @Test
    void theSqlOfEachOperation() {
        h.run();
        db.answer(new String[]{"Tables"});
        db.changed(0);
        Ticket t = new Ticket(h, "t'1");
        t.store();
        assertEquals("INSERT INTO tickets(id,owner,status) VALUES('t''1','kane','open');", db.lastSql());
        t.save();
        assertEquals("UPDATE tickets SET id='t''1',owner='kane',status='open' WHERE id='t''1';", db.lastSql());
        t.load();
        assertEquals("SELECT * FROM tickets WHERE id='t''1';", db.lastSql());
        t.delete();
        assertEquals("DELETE FROM tickets WHERE id='t''1';", db.lastSql());
        h.delete("x");
        assertEquals("DELETE FROM tickets WHERE id='x';", db.lastSql());
        h.drop();
        assertEquals("DROP TABLE tickets;", db.lastSql());
    }

    @Test
    void anObjectWithoutAnIdIsNotStored() {
        h.run();
        db.answer(new String[]{"Tables"});
        db.changed(0);
        int n = db.queries.size();
        new Ticket(h, null) { }.getID();
        CRUDObject noId = new CRUDObject(h);
        assertEquals("null", noId.getID());
        noId.store();
        assertEquals(n, db.queries.size());
        assertTrue(JBendExtension.log().contains("unassigned ID"));
    }

    @Test
    void objectFieldAccess() {
        Ticket t = new Ticket(h, "t1");
        assertEquals("kane", t.getFieldValue("owner"));
        assertEquals("kane", t.getField("owner"));
        assertEquals("t1", t.getFieldValue("id"), "fields of CRUDObject itself too");
        assertNull(CRUDObject.getFieldValue(t, "nope"));
        t.setFieldValue("owner", "sam");
        assertEquals("sam", t.getFieldValue("owner"));
        t.setFieldValue("id", "ignored");
        assertEquals("t1", t.getID(), "the id is never overwritten this way");
        CRUDObject.setFieldValue(t, "nope", "x"); // logged, not thrown
        t.setFields(new String[]{"owner", "priority"}, new Object[]{"lee", 9});
        assertEquals("lee", t.getFieldValue("owner"));
        assertEquals(2, t.getFieldValue("priority"), "priority is not a saved field");
        t.setKey("k");
        assertEquals("k", t.getKey());
        t.setID("t9");
        assertEquals("t9", t.getID());
        t.setUpdated(true);
        assertTrue(t.isUpdated());
        assertArrayEquals(new String[]{"handler", "id", "loaded", "updated", "loadFn"}, t.fieldNames_include_all());
        CRUDObject.testCRUDObject();
    }

    @Test
    void setFieldsInIgnoreMode() {
        CRUDHandler<Ticket> all = new CRUDHandler<>("tickets", "id", true);
        all.assignClass(Ticket.class);
        all.setIgnoreFields(new String[]{"scratch"});
        Ticket t = new Ticket(all, "t1");
        t.setFields(new String[]{"owner", "scratch"}, new Object[]{"lee", "changed"});
        assertEquals("lee", t.getFieldValue("owner"));
        assertEquals("not saved", t.getFieldValue("scratch"));
    }

    @Test
    void loadCallsTheFunctionThenOnLoad() {
        StringBuilder order = new StringBuilder();
        Ticket t = new Ticket(h, "t1") {
            @Override public void onLoad() { order.append("onLoad"); }
        };
        h.run();
        db.answer(new String[]{"Tables"});
        db.changed(0);
        t.LOAD(x -> { order.append("fn,"); return null; });
        db.answer(new String[]{"id", "owner", "status"}, new String[]{"t1", "zed", "done"});
        assertEquals("fn,onLoad", order.toString());
        assertTrue(t.loaded());
        assertEquals("zed", t.getFieldValue("owner"));
        t.LOAD();
        assertEquals("fn,onLoadonLoad", order.toString(), "the function runs once");
    }

    @Test
    void misc() {
        CRUDHandler.DEBUG_CRUD = true;
        try {
            h.start();
            assertTrue(JBendExtension.log().contains("[CRUD]"));
        } finally {
            CRUDHandler.DEBUG_CRUD = false;
        }
        h.serverAction(null);
        h.go();
        assertEquals("SHOW TABLES LIKE 'tickets';", db.lastSql());
    }
}
