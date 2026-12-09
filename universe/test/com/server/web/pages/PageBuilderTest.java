package com.server.web.pages;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.testkit.JBendExtension;
import com.testkit.TestKit;

/** The 2020 .ui page format. */
@ExtendWith(JBendExtension.class)
class PageBuilderTest {

    @TempDir
    Path tmp;

    /** PageBuilder reads from res/front/; reach the temp file from there. */
    private String ui(String text) {
        Path f = TestKit.write(tmp.resolve("page.ui"), text);
        return Paths.get("res/front").toAbsolutePath().relativize(f.toAbsolutePath()).toString();
    }

    @Test
    void headerFromTheFirstThreeLines() {
        String html = PageBuilder.load(ui("My Page\nA page about things\n[one,two, three]\n<p>body</p>\n"));
        assertTrue(html.startsWith("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<title>My Page</title>\n"), html);
        assertTrue(html.contains("<meta name=\"description\" content=\"A page about things\">"));
        assertTrue(html.contains("<meta name=\"keywords\" content=\"one,two, three\">"));
        assertTrue(html.contains("<body>\n<p>body</p>\n</body>\n</html>\n"), html);
        assertFalse(html.contains("[one"), "the header lines are not repeated in the body");
    }

    @Test
    void navbarPlaceholder() {
        String html = PageBuilder.load(ui("T\nD\n[k]\n[navbar]\n<p>x</p>\n"));
        assertTrue(html.contains("<nav>\n<ul>\n<li><a href=\"/\">Home</a></li>\n</ul>\n</nav>"), html);
    }

    @Test
    void builderFunctionsBecomePlaceholders() {
        String html = PageBuilder.load(ui("T\nD\n[k]\n$[table(users) form(login)]\n"));
        assertTrue(html.contains("<p> PageBuilder Placeholder for Function: table(users) </p>"), html);
        assertTrue(html.contains("<p> PageBuilder Placeholder for Function:  form(login) </p>"), html);
    }

    @Test
    void mismatchedFunctionsAreASyntaxError() {
        String html = PageBuilder.load(ui("T\nD\n[k]\n$[f(a,b)]\n"));
        assertTrue(html.contains("PageBuilder Syntax Error for f(a,b)"), html);
    }
}
