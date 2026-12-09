package com.db;

import java.util.ArrayList;
import java.util.List;

import com.Main;

/** A database manager that keeps the statements it is given instead of running them. */
public class RecordingDatabase extends DatabaseManager {

    public final List<Query> queries = new ArrayList<>();

    /** Install one in the current launcher. */
    public static RecordingDatabase install() {
        RecordingDatabase r = new RecordingDatabase();
        Main.launcher.loadThread(r, "DatabaseManager");
        return r;
    }

    /** Never connects to anything, even when the launcher starts it. */
    @Override
    public void run() { }

    @Override
    public void query(Query q) {
        queries.add(q);
    }

    public String lastSql() {
        return queries.get(queries.size() - 1).contents();
    }

    /** Finish the last statement as if it returned these rows. */
    public void answer(String[] columns, String[]... rows) {
        Query q = queries.get(queries.size() - 1);
        List<String[]> r = new ArrayList<>();
        for (String[] row : rows)
            r.add(row);
        q.getAttachedServerQuery().complete(columns, r, 0);
    }

    /** Finish the last statement as a change to {@code n} rows. */
    public void changed(int n) {
        queries.get(queries.size() - 1).getAttachedServerQuery().complete(new String[0], new ArrayList<>(), n);
    }

    public void fail(String why) {
        queries.get(queries.size() - 1).getAttachedServerQuery().fail(why);
    }
}
