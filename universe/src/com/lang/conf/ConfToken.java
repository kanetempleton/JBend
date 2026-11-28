package com.lang.conf;

/** One token of a config file: a word, a block header, the app-id line, or a line break. */
public class ConfToken {

    public enum Type { APP_ID, BLOCK, WORD, NEWLINE, BLANK }

    public final Type type;
    public final String text;
    public final int line;

    public ConfToken(Type type, String text, int line) {
        this.type = type;
        this.text = text;
        this.line = line;
    }

    @Override
    public String toString() { return type + (text.isEmpty() ? "" : "(" + text + ")"); }
}
