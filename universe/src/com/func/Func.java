package com.func;

/** A line inside a block: a function name and its arguments, for example {@code listen 8080}. */
public class Func extends ConfFunction {
    public Func(String name, String[] args, int line) {
        super(name, args, line);
    }
}
