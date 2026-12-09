package com.func;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ConfFunctionTest {

    @Test
    void argsByIndexAreSafeOutOfRange() {
        Func f = new Func("listen", new String[]{"80"}, 3);
        assertEquals("80", f.args(0));
        assertEquals("", f.args(1));
        assertEquals("", f.args(-1));
    }

    @Test
    void nullArgsBecomeEmpty() {
        Fed f = new Fed("", null, 9);
        assertArrayEquals(new String[0], f.args());
        assertEquals(9, f.line());
    }

    @Test
    void toStringNamesKindArgsAndLine() {
        assertEquals("Func listen 80 81 (line 3)", new Func("listen", new String[]{"80", "81"}, 3).toString());
        assertEquals("Def tcp (line 1)", new Def("tcp", new String[0], 1).toString());
        assertEquals("AppDef shop shop (line 1)", new AppDef("shop", new String[]{"shop"}, 1).toString());
    }

    @Test
    void functionNameIsTheBlockOrCommand() {
        assertEquals("webserver", new Def("webserver", null, 1).function_name());
    }
}
