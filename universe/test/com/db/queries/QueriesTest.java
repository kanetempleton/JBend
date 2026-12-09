package com.db.queries;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.db.DatabaseUtility;
import com.db.RecordingDatabase;
import com.db.ServerQuery;
import com.testkit.JBendExtension;

/** The SQL each 1.x query class builds. */
@ExtendWith(JBendExtension.class)
class QueriesTest {

    private RecordingDatabase db;
    private final DatabaseUtility table = new DatabaseUtility("tickets") {
        @Override public void serverAction(ServerQuery q) { }
    };

    @BeforeEach
    void install() {
        db = RecordingDatabase.install();
    }

    private static String[] a(String... s) { return s; }

    @Test
    void createAndDropTable() {
        new CreateTableQuery(table, "id INT, title TEXT");
        assertEquals("CREATE TABLE IF NOT EXISTS tickets(id INT, title TEXT);", db.lastSql());
        new DeleteTableQuery(table);
        assertEquals("DROP TABLE tickets;", db.lastSql());
    }

    @Test
    void createTableFromACrudHandler() {
        com.db.crud.CRUDHandler<com.db.crud.Note> h = new com.db.crud.CRUDHandler<>("notes", "id");
        h.assignClass(com.db.crud.Note.class);
        h.setSaveFields(new String[]{"title"});
        new CreateTableQuery(h);
        assertEquals("CREATE TABLE IF NOT EXISTS notes(id VARCHAR(63) PRIMARY KEY UNIQUE, title VARCHAR(128));", db.lastSql());
        new CreateTableQuery(table, h);
        assertEquals("CREATE TABLE IF NOT EXISTS tickets(id VARCHAR(63), title VARCHAR(128));", db.lastSql());
    }

    @Test
    void tableExists() {
        List<String> seen = new ArrayList<>();
        TableExistsQuery q = new TableExistsQuery(table) {
            @Override public void finish() { seen.add(getReturnValue()); }
        };
        assertEquals("SHOW TABLES LIKE 'tickets';", db.lastSql());
        db.answer(a("Tables_in_db"), a("tickets"));
        new TableExistsQuery(table) {
            @Override public void finish() { seen.add(getReturnValue()); }
        };
        db.answer(a("Tables_in_db"));
        assertEquals(List.of("true", "false"), seen);
        assertEquals("true", q.getReturnValue());
    }

    @Test
    void columnInfo() {
        List<String> seen = new ArrayList<>();
        new ColumnInfoQuery(table, "both") {
            @Override public void finish() { seen.add(getReturnValue()); }
        };
        assertEquals("SHOW COLUMNS FROM tickets;", db.lastSql());
        db.answer(a("Field", "Type"), a("id", "varchar(63)"), a("title", "text"));
        assertEquals(List.of("id;:;title;:;;;;;varchar(63);:;text;:;"), seen);
        new ColumnInfoQuery(table, "names", true);
        db.answer(a("Field", "Type"));
    }

    @Test
    void addColumns() {
        new AddColumnQuery(table, "due", "TEXT", "'none'");
        assertEquals("ALTER TABLE tickets ADD COLUMN due TEXT NOT NULL DEFAULT 'none';", db.lastSql());
        new AddColumnQuery(table, "due", "TEXT");
        assertEquals("ALTER TABLE tickets ADD COLUMN due TEXT;", db.lastSql());
        new AddColumnQuery(table, a("a INT", "b TEXT"), "'x'");
        assertEquals("ALTER TABLE tickets ADD COLUMN a INT NOT NULL DEFAULT 'x', ADD COLUMN b TEXT NOT NULL DEFAULT 'x';", db.lastSql());
        new AddColumnQuery(table, a("a INT", "b TEXT"), null);
        assertEquals("ALTER TABLE tickets ADD COLUMN a INT, ADD COLUMN b TEXT;", db.lastSql());
    }

    @Test
    void alterAndDropColumns() {
        new AlterColumnTypeQuery(table, "qty", "BIGINT");
        assertEquals("ALTER TABLE tickets MODIFY qty BIGINT;", db.lastSql());
        new DropColumnQuery(table, "old");
        assertEquals("ALTER TABLE tickets DROP COLUMN old;", db.lastSql());
        new DropColumnQuery(table, a("a", "b", "c"));
        assertEquals("ALTER TABLE tickets DROP COLUMN a, DROP COLUMN b, DROP COLUMN c;", db.lastSql());
    }

    @Test
    void insert() {
        new InsertEntryQuery(table, a("id", "qty"), a("'x1'", "4"));
        assertEquals("INSERT INTO tickets(id,qty) VALUES('x1',4);", db.lastSql());
        new InsertEntryQuery(table, a("id", "title", "qty", "note"), a("VARCHAR(63)", "TEXT", "INT", "varchar(10)"), a("x1", "it's", "4", "a\\b"));
        assertEquals("INSERT INTO tickets(id,title,qty,note) VALUES('x1','it''s',4,'a\\\\b');", db.lastSql());
        new InsertEntryQuery(table, a("id"), a("TEXT", "INT"), a("x"));
        assertEquals("INSERT INTO tickets(id) VALUES(parsing error);", db.lastSql(), "mismatched arrays make SQL that fails rather than inserting wrong data");
    }

    @Test
    void escape() {
        assertEquals("it''s", InsertEntryQuery.escape("it's"));
        assertEquals("a\\\\b", InsertEntryQuery.escape("a\\b"));
        assertEquals("\\\\''; DROP TABLE x; --", InsertEntryQuery.escape("\\'; DROP TABLE x; --"));
        assertEquals("", InsertEntryQuery.escape(null));
    }

    @Test
    void select() {
        new SelectQuery(table, a("id", "title"), a("status", "owner"), a("'open'", "'kane'"));
        assertEquals("SELECT id,title FROM tickets WHERE status='open' AND owner='kane';", db.lastSql());
        new SelectQuery(table, a("status"), a("'open'"));
        assertEquals("SELECT * FROM tickets WHERE status='open';", db.lastSql());
        new SelectQuery(table, "id", "'x1'");
        assertEquals("SELECT * FROM tickets WHERE id='x1';", db.lastSql());
        new SelectQuery(table, a("title"), "id", "'x1'");
        assertEquals("SELECT title FROM tickets WHERE id='x1';", db.lastSql());
        new SelectQuery(table, a("x"), a("a", "b"), a("1"));
        assertEquals("SELECT x FROM tickets WHERE mismatch;", db.lastSql());
    }

    @Test
    void updateAndDelete() {
        new UpdateQuery(table, a("status", "qty"), a("'closed'", "0"), a("id"), a("'x1'"));
        assertEquals("UPDATE tickets SET status='closed',qty=0 WHERE id='x1';", db.lastSql());
        new UpdateQuery(table, a("status"), a("'closed'"), a("id", "owner"), a("'x1'", "'kane'"));
        assertEquals("UPDATE tickets SET status='closed' WHERE id='x1' AND owner='kane';", db.lastSql());
        new DeleteQuery(table, a("id"), a("'x1'"));
        assertEquals("DELETE FROM tickets WHERE id='x1';", db.lastSql());
        new DeleteQuery(table, a("id", "owner"), a("'x1'", "'kane'"));
        assertEquals("DELETE FROM tickets WHERE id='x1' AND owner='kane';", db.lastSql());
    }
}
