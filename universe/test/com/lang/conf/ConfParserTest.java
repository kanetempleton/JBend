package com.lang.conf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.func.AppDef;
import com.func.ConfFunction;
import com.func.Def;
import com.func.Fed;
import com.func.Func;

class ConfParserTest {

    private static List<ConfFunction> parse(String text) {
        return ConfParser.parse(ConfLexer.lex(text));
    }

    /** Kind and name of each function: "Def webserver", "Func listen", "Fed". */
    private static List<String> shape(String text) {
        List<String> out = new ArrayList<>();
        for (ConfFunction f : parse(text))
            out.add(f.getClass().getSimpleName() + (f instanceof Fed ? "" : " " + f.function_name()));
        return out;
    }

    @Test
    void aBlockBecomesDefFuncsAndFed() {
        assertEquals(List.of("Def webserver", "Func listen", "Func home", "Fed"), shape("webserver:\nlisten 80\nhome res\n"));
    }

    @Test
    void funcArgumentsExcludeTheName() {
        Func f = (Func) parse("tcp:\ngreeting hello world").get(1);
        assertEquals("greeting", f.function_name());
        assertArrayEquals(new String[]{"hello", "world"}, f.args());
        assertEquals(2, f.line());
    }

    @Test
    void aBlankLineEndsTheBlock() {
        assertEquals(List.of("Def a", "Func x", "Fed", "Func set"), shape("a:\nx 1\n\nset k v"));
    }

    @Test
    void theNextBlockEndsThePreviousOne() {
        assertEquals(List.of("Def a", "Func x", "Fed", "Def b", "Func y", "Fed"), shape("a:\nx 1\nb:\ny 2"));
    }

    @Test
    void endOfFileEndsTheLastBlock() {
        List<ConfFunction> p = parse("a:\nx 1");
        assertInstanceOf(Fed.class, p.get(p.size() - 1));
        assertEquals(2, p.get(p.size() - 1).line());
    }

    @Test
    void extraBlankLinesAreHarmless() {
        assertEquals(List.of("Def a", "Fed", "Def b", "Fed"), shape("\n\na:\n\n\n\nb:\n\n"));
    }

    @Test
    void appIdBecomesAppDef() {
        List<ConfFunction> p = parse("app-id:shop\n");
        assertInstanceOf(AppDef.class, p.get(0));
        assertEquals("shop", p.get(0).args(0));
    }

    @Test
    void linesOutsideBlocksAreTopLevelFuncs() {
        assertEquals(List.of("Func set", "Func debug"), shape("set a b\ndebug 1"));
    }

    @Test
    void emptyInputIsAnEmptyProgram() {
        assertEquals(0, parse("").size());
        assertEquals(0, parse("# nothing\n\n").size());
    }

    @Test
    void defCarriesItsLine() {
        Def d = (Def) parse("\n\nwebsocket:").get(0);
        assertEquals("websocket", d.function_name());
        assertEquals(3, d.line());
    }
}
