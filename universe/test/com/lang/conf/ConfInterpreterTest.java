package com.lang.conf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.func.ConfFunction;
import com.func.Def;
import com.func.Fed;

class ConfInterpreterTest {

    // PATH is set in every environment the tests run in; this name never is.
    private static String path;
    private static final String UNSET = "JBEND_TEST_SURELY_UNSET_VARIABLE";

    @BeforeAll
    static void env() {
        path = System.getenv("PATH");
        assumeTrue(path != null && System.getenv(UNSET) == null);
    }

    private static String arg(String line) {
        List<ConfFunction> p = ConfInterpreter.load(line);
        return p.get(0).args(0);
    }

    @Test
    void envPrefixTakesTheWholeArgument() {
        assertEquals(path, arg("source env:PATH"));
        assertTrue(ConfInterpreter.problems.isEmpty());
    }

    @Test
    void missingEnvVariableIsAProblemAndBecomesEmpty() {
        assertEquals("", arg("source env:" + UNSET));
        assertEquals(1, ConfInterpreter.problems.size());
        assertTrue(ConfInterpreter.problems.get(0).contains(UNSET));
        assertTrue(ConfInterpreter.problems.get(0).startsWith("line 1:"));
    }

    @Test
    void envWithNothingAfterItIsLeftAlone() {
        assertEquals("env:", arg("x env:"));
    }

    @Test
    void dollarBraceIsReplacedInsideText() {
        assertEquals("a-" + path + "-b", arg("x a-${PATH}-b"));
    }

    @Test
    void fallbackIsUsedWhenUnset() {
        assertEquals("http://localhost:8080", arg("x http://${" + UNSET + ":-localhost}:8080"));
        assertTrue(ConfInterpreter.problems.isEmpty());
    }

    @Test
    void emptyFallbackIsAllowed() {
        assertEquals("ab", arg("x a${" + UNSET + ":-}b"));
        assertTrue(ConfInterpreter.problems.isEmpty());
    }

    @Test
    void setVariableWinsOverFallback() {
        assertEquals(path, arg("x ${PATH:-nope}"));
    }

    @Test
    void unsetWithoutFallbackIsAProblem() {
        assertEquals("[]", arg("x [${" + UNSET + "}]"));
        assertEquals(1, ConfInterpreter.problems.size());
    }

    @Test
    void severalVariablesInOneArgument() {
        assertEquals(path + "/" + path, arg("x ${PATH}/${PATH}"));
    }

    @Test
    void replacementTextIsNotReinterpreted() {
        // a value containing $ or \\ must come through literally
        assertEquals("$1\\\\", arg("x ${" + UNSET + ":-$1\\\\}"));
    }

    @Test
    void problemsAreClearedForEachFile() {
        ConfInterpreter.load("x ${" + UNSET + "}");
        assertFalse(ConfInterpreter.problems.isEmpty());
        ConfInterpreter.load("x y");
        assertTrue(ConfInterpreter.problems.isEmpty());
    }

    @Test
    void lineNumbersSurviveInterpretation() {
        List<ConfFunction> p = ConfInterpreter.load("\n\ntcp:\nlisten ${" + UNSET + ":-9000}");
        assertEquals("9000", p.get(1).args(0));
        assertEquals(4, p.get(1).line());
    }

    @Test
    void blockMarkersPassThroughUnchanged() {
        List<ConfFunction> p = ConfInterpreter.load("tcp:\nlisten 1\n");
        assertTrue(ConfInterpreter.isDef(p.get(0)));
        assertTrue(p.get(0) instanceof Def);
        assertTrue(ConfInterpreter.isFed(p.get(2)));
        assertTrue(p.get(2) instanceof Fed);
        assertFalse(ConfInterpreter.isAppDef(p.get(0)));
        assertTrue(ConfInterpreter.isAppDef(ConfInterpreter.load("app-id:x").get(0)));
    }
}
