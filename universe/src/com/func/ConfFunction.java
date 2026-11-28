package com.func;

/**
 * One instruction from {@code application.conf}, as the launcher sees it after
 * lexing and parsing. There are four kinds: {@link AppDef} (the
 * {@code app-id:} line), {@link Def} (a block opening, like
 * {@code webserver:}), {@link Func} (a line inside a block, like
 * {@code listen 8080}) and {@link Fed} (the end of a block).
 */
public abstract class ConfFunction {

    private final String name;
    private final String[] args;
    private final int line;

    protected ConfFunction(String name, String[] args, int line) {
        this.name = name;
        this.args = args == null ? new String[0] : args;
        this.line = line;
    }

    /** The block name for a Def, the function name for a Func. */
    public String function_name() { return name; }
    public String[] args() { return args; }
    /** Argument {@code i}, or an empty string if there are fewer. */
    public String args(int i) { return i >= 0 && i < args.length ? args[i] : ""; }
    /** The line of the config file this came from, for error messages. */
    public int line() { return line; }

    @Override
    public String toString() {
        return getClass().getSimpleName() + " " + name + (args.length > 0 ? " " + String.join(" ", args) : "") + " (line " + line + ")";
    }
}
