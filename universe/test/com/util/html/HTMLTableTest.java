package com.util.html;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.extension.ExtendWith(com.testkit.JBendExtension.class)
class HTMLTableTest {

    private static final String[] COLS = {"id", "name", "notes"};
    private static final String[][] DATA = {{"1", "Ann", "x"}, {"2", "Bob", "y"}};

    @Test
    void rendersHeaderAndRows() {
        assertEquals("<table><tr><th>id</th><th>name</th><th>notes</th></tr><tr><th>1</th><th>Ann</th><th>x</th></tr>"
                + "<tr><th>2</th><th>Bob</th><th>y</th></tr></table>", new HTMLTable(COLS, DATA).toString());
    }

    @Test
    void idAndStyles() {
        HTMLTable t = new HTMLTable("people", COLS, DATA);
        t.appendStyle("class='wide'");
        t.addBasicBorders();
        assertTrue(t.toString().startsWith("<table id='people'  class='wide' border='1px solid black'><tr>"), t.toString());
    }

    @Test
    void emptyDataIsAnEmptyTable() {
        assertEquals("<table></table>", new HTMLTable(COLS, new String[0][]).toString());
        assertEquals("<table></table>", HTMLGenerator.generateTable(COLS, new String[0][]));
    }

    @Test
    void generatorMatchesTheTable() {
        assertEquals(new HTMLTable("", COLS, DATA).toString(), HTMLGenerator.generateTable(COLS, DATA));
        assertTrue(HTMLGenerator.generateTable("t", COLS, DATA).startsWith("<table id='t'>"));
        new HTMLGenerator();
    }

    @Test
    void appendColumn() {
        HTMLTable t = new HTMLTable(COLS, DATA);
        t.appendColumnToEnd("edit", "go");
        assertTrue(t.toString().contains("<th>edit</th>"));
        assertTrue(t.toString().contains("<th>y</th><th>go</th></tr>"));
        t.printColumnData();
    }

    @Test
    void links() {
        HTMLTable t = new HTMLTable(COLS, DATA);
        t.addHrefToColumn("name", "/person");
        assertTrue(t.toString().contains("<th><a href=\"/person?name=Ann\">Ann</a></th>"), t.toString());
        HTMLTable u = new HTMLTable(COLS, DATA);
        u.addHrefToColumn("name", "/person", "id");
        assertTrue(u.toString().contains("<a href=\"/person?name=2\">Bob</a>"), u.toString());
        HTMLTable v = new HTMLTable(COLS, DATA);
        v.addHrefToColumn("name", "/t", "id", "ignored");
        assertTrue(v.toString().contains("<a href=\"/t?id=1\">Ann</a>"), v.toString());
    }

    @Test
    void formRow() {
        HTMLTable t = new HTMLTable(COLS, DATA);
        t.addFormToRow("id", "2", "id", "notes");
        String s = t.toString();
        assertTrue(s.contains("<p id=\"data_id\">2</p>"), s);
        assertTrue(s.contains("<input id=\"form_name\" type=\"text\" value=\"Bob\">"), s);
        assertTrue(s.contains("<textarea id=\"form_notes\" value=\"y\">y</textarea>"), s);
        assertTrue(s.contains("<th>Ann</th>"), "other rows are untouched");
        HTMLTable u = new HTMLTable(COLS, DATA);
        u.addFormToRow("id", "1");
        assertTrue(u.toString().contains("<input id=\"form_id\" type=\"text\" value=\"1\">"));
        HTMLTable w = new HTMLTable(COLS, DATA);
        w.addFormToRow("id", "1", "id");
        assertTrue(w.toString().contains("<p id=\"data_id\">1</p>"));
    }

    @Test
    void formRowFindsRowsBeyondTheColumnCount() {
        String[][] many = {{"1", "a", "x"}, {"2", "b", "x"}, {"3", "c", "x"}, {"4", "d", "x"}, {"5", "e", "x"}};
        HTMLTable t = new HTMLTable(COLS, many);
        t.addFormToRow("id", "5");
        assertTrue(t.toString().contains("value=\"e\""), "row 5 of 5, in a table of 3 columns");
    }
}
