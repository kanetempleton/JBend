package com.lang.conf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.lang.conf.ConfToken.Type;

class ConfLexerTest {

    /** The tokens as compact strings, e.g. WORD(listen) WORD(8080) NEWLINE. */
    private static List<String> lex(String text) {
        List<String> out = new ArrayList<>();
        for (ConfToken t : ConfLexer.lex(text))
            out.add(t.toString());
        return out;
    }

    @Test
    void wordsAreSplitOnSpacesAndTabs() {
        assertEquals(List.of("WORD(listen)", "WORD(8080)", "NEWLINE"), lex("listen \t 8080"));
    }

    @Test
    void blockHeaderIsOneWordEndingInColon() {
        assertEquals(List.of("BLOCK(webserver)", "NEWLINE"), lex("webserver:"));
    }

    @Test
    void appIdLineNamesTheApplication() {
        assertEquals(List.of("APP_ID(shop)", "NEWLINE"), lex("app-id:shop"));
    }

    @Test
    void bareAppIdWithoutNameIsAnOrdinaryBlock() {
        assertEquals(List.of("BLOCK(app-id)", "NEWLINE"), lex("app-id:"));
    }

    @Test
    void aUrlIsAWordNotABlock() {
        assertEquals(List.of("WORD(mysql://u:p@host/db:)", "NEWLINE"), lex("mysql://u:p@host/db:"));
    }

    @Test
    void aLoneColonIsAWord() {
        assertEquals(List.of("WORD(:)", "NEWLINE"), lex(":"));
    }

    @Test
    void twoWordsEndingInColonAreNotABlock() {
        assertEquals(List.of("WORD(set)", "WORD(a:)", "NEWLINE"), lex("set a:"));
    }

    @Test
    void hashStartsACommentAtLineStartOrAfterWhitespace() {
        assertEquals(List.of("WORD(listen)", "WORD(80)", "NEWLINE"), lex("listen 80 # the port"));
        assertEquals(List.of(), lex("# only a comment"));
        assertEquals(List.of(), lex("   # indented comment"));
    }

    @Test
    void hashInsideAWordIsKept() {
        assertEquals(List.of("WORD(a#b)", "NEWLINE"), lex("a#b"));
    }

    @Test
    void hashAfterASpaceIsAComment() {
        assertEquals(List.of("WORD(set)", "WORD(color)", "NEWLINE"), lex("set color #fff"));
        assertEquals(List.of("WORD(set)", "WORD(color)", "WORD(#fff)", "NEWLINE"), lex("set color \"#fff\""));
    }

    @Test
    void quotesKeepSpacesAndHashes() {
        assertEquals(List.of("WORD(greeting)", "WORD(hello there # friend)", "NEWLINE"), lex("greeting \"hello there # friend\""));
    }

    @Test
    void emptyQuotesMakeAnEmptyWord() {
        List<ConfToken> t = ConfLexer.lex("credentials root \"\"");
        assertEquals(4, t.size());
        assertEquals(Type.WORD, t.get(2).type);
        assertEquals("", t.get(2).text);
    }

    @Test
    void quotesJoinWithAdjacentText() {
        List<ConfToken> t = ConfLexer.lex("pre\"fix x\"post");
        assertEquals("prefix xpost", t.get(0).text);
    }

    @Test
    void blankLineIsATokenButACommentLineIsNot() {
        assertEquals(List.of("BLOCK(tcp)", "NEWLINE", "BLANK", "BLOCK(app)", "NEWLINE"), lex("tcp:\n\napp:"));
        assertEquals(List.of("BLOCK(tcp)", "NEWLINE", "WORD(listen)", "WORD(1)", "NEWLINE"), lex("tcp:\n# note\nlisten 1"));
    }

    @Test
    void whitespaceOnlyLineIsBlank() {
        List<ConfToken> t = ConfLexer.lex("  \t ");
        assertEquals(1, t.size());
        assertEquals(Type.BLANK, t.get(0).type);
    }

    @Test
    void windowsLineEndingsAreAccepted() {
        assertEquals(List.of("BLOCK(tcp)", "NEWLINE", "WORD(listen)", "WORD(9)", "NEWLINE"), lex("tcp:\r\nlisten 9\r\n").subList(0, 5));
    }

    @Test
    void tokensRecordTheirLineNumbers() {
        List<ConfToken> t = ConfLexer.lex("a:\n\n\nlisten 5");
        ConfToken listen = t.get(t.size() - 3);
        assertEquals("listen", listen.text);
        assertEquals(4, listen.line);
    }

    @Test
    void tokenToStringOmitsEmptyText() {
        assertEquals("NEWLINE", new ConfToken(Type.NEWLINE, "", 1).toString());
        assertTrue(new ConfToken(Type.WORD, "x", 1).toString().contains("(x)"));
    }
}
