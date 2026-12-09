package com.db.queries;

import com.db.DatabaseUtility;
import com.db.ServerQuery;
import com.util.Tools;

public class UpdateQuery extends ServerQuery {


    public UpdateQuery(DatabaseUtility U, String[] setFields, String[] setValues, String[] condFields, String[] condVals) {
        super(U, "UPDATE " + U.getTable() + " SET " + setstring(setFields,setValues) + " WHERE " + condstring(condFields,condVals) + ";");
    }

    private static String setstring(String[] setFields, String[] setValues) {
        return Tools.comma_string(setFields,setValues,"=");
    }

    // Equality conditions only, joined with AND. Values go in as given, so quote text values.
    private static String condstring(String[] condF, String[] condV) {
        return Tools.separated_string(condF,condV,"="," AND ");
    }
}