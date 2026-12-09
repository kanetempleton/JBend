package com.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import com.testkit.JBendExtension;

/** The helper classes in com.util. */
@ExtendWith(JBendExtension.class)
class ToolsTest {

    @TempDir
    Path tmp;

    // ---------------------------------------------------------------- Tools

    @Test
    void subtractIsTheSymmetricDifference() {
        assertArrayEquals(new Object[]{"c", "d"}, Tools.subtract(new Object[]{"a", "b", "c"}, new Object[]{"a", "b", "d"}));
        assertArrayEquals(new Object[0], Tools.subtract(new Object[]{"a"}, new Object[]{"a"}));
        assertArrayEquals(new Object[]{"x"}, Tools.subtract(new Object[]{"x"}, new Object[0]));
    }

    @Test
    void containsAndFieldValuePair() {
        assertTrue(Tools.contains(new Object[]{"a", 1}, 1));
        assertFalse(Tools.contains(new Object[]{"a"}, "b"));
        String[] f = {"id", "name"}, v = {"1", "kane"};
        assertTrue(Tools.fieldValuePair(f, v, "name", "kane"));
        assertFalse(Tools.fieldValuePair(f, v, "name", "1"));
        assertFalse(Tools.fieldValuePair(f, new String[]{"1"}, "id", "1"), "mismatched lengths");
    }

    @Test
    void stringForms() {
        assertEquals("[ a, b ]", Tools.string(new Object[]{"a", "b"}));
        assertEquals("[ 1, 2 ]", Tools.string(new int[]{1, 2}));
        assertEquals("{ [ a ]\n[ b ] }", Tools.string(new Object[][]{{"a"}, {"b"}}));
        assertEquals("{ [ 1 ]\n[ 2 ] }", Tools.string(new int[][]{{1}, {2}}));
        assertEquals("[ x, y ]", Tools.string(new ArrayList<>(List.of("x", "y"))));
        assertEquals("[ ", Tools.string(new Object[0]), "1.x behaviour for an empty array");
    }

    @Test
    void separatedStrings() {
        assertEquals("a,b,c", Tools.comma_string(new Object[]{"a", "b", "c"}));
        assertEquals("a=1,b=2", Tools.comma_string(new Object[]{"a", "b"}, new Object[]{"1", "2"}, "="));
        assertEquals("a=1 AND b=2", Tools.separated_string(new Object[]{"a", "b"}, new Object[]{"1", "2"}, "=", " AND "));
        assertEquals("a b", Tools.space(new String[]{"a", "b"}));
        assertEquals("a::b", Tools.tokenize(new String[]{"a", "b"}, "::"));
        assertEquals("", Tools.comma_string(new Object[0]));
    }

    @Test
    void arrays() {
        String[] a = {"x", "y"};
        String[] copy = Tools.newInstance(a);
        assertArrayEquals(a, copy);
        assertNotSame(a, copy);
        assertArrayEquals(new String[]{"1", "2"}, Tools.string_array(new Object[]{1, 2}));
        assertArrayEquals(new Object[]{"q"}, Tools.A((Object) "q"));
        assertArrayEquals(new String[]{"q"}, Tools.A("q"));
        assertArrayEquals(new Object[]{1, 2}, Tools.A(1, 2));
        assertArrayEquals(new String[]{"b", "c"}, Tools.substring_array(new String[]{"a", "b", "c", "d"}, 1, 2));
    }

    @Test
    void joins() {
        assertArrayEquals(new Object[]{1, 2, 3}, Tools.join(new Object[]{1}, new Object[]{2, 3}));
        assertArrayEquals(new Object[]{0, 1}, Tools.join((Object) 0, new Object[]{1}));
        assertArrayEquals(new Object[]{1, 2}, Tools.join((Object) 1, (Object) 2));
        assertArrayEquals(new Object[]{1, 2}, Tools.join(new Object[]{1}, (Object) 2));
        assertArrayEquals(new String[]{"a", "b", "c"}, Tools.join(new String[]{"a"}, new String[]{"b", "c"}));
        assertArrayEquals(new String[]{"id", "a"}, Tools.join("id", new String[]{"a"}));
        assertArrayEquals(new String[]{"a", "end"}, Tools.join(new String[]{"a"}, "end"));
        assertArrayEquals(new String[]{"a", "b"}, Tools.join("a", "b"));
    }

    @Test
    void prefixedKeys() {
        HashMap<String, String> m = new HashMap<>();
        m.put("c-config", "1");
        m.put("c-data", "2");
        m.put("other", "3");
        String[] k = Tools.filter_keys_prefix(m, "c-");
        Arrays.sort(k);
        assertArrayEquals(new String[]{"config", "data"}, k);
        assertEquals("rest", Tools.chop.apply(new String[]{"c-rest", "c-"}));
        assertEquals("", Tools.chop.apply(new String[]{"x", "c-"}));
        assertEquals("x", Tools.chop_matches_only.apply(new String[]{"x", "c-"}));
        Tools.testchop();
    }

    @Test
    void smallFunctions() {
        assertEquals(8, Tools.dbl.apply(4));
        assertEquals("abab", Tools.doubleString("ab"));
        assertArrayEquals(new Object[]{2, 4}, new Tools().map(new Object[]{1, 2}, x -> (Integer) x * 2));
        Object[] a = {1};
        Tools.append(a, 2); // 1.x: does not change the array (Java passes references by value)
        assertArrayEquals(new Object[]{1}, a);
        int[] b = {1};
        Tools.append(b, 2);
        Tools.append(new int[][]{{1}}, 2, 0);
        Tools.append(new Object[][]{{1}}, 2, 0);
        assertArrayEquals(new int[]{1}, b);
    }

    // ----------------------------------------------------------- ArrayUtils

    @Test
    void arrayUtils() {
        Object[] x = {"a", "b", "c", "d"};
        assertArrayEquals(new Object[]{"b", "c"}, ArrayUtils.subarray(x, 1, 2));
        assertNull(ArrayUtils.subarray(x, 2, 9));
        assertArrayEquals(new Object[]{"a", "b"}, ArrayUtils.to(x, 1));
        assertArrayEquals(new Object[]{"c", "d"}, ArrayUtils.from(x, 2));
        assertEquals(2, ArrayUtils.equals_at(x, "c"));
        assertEquals(-1, ArrayUtils.equals_at(x, "z"));
        assertTrue(ArrayUtils.bounds_check(x, 3));
        assertFalse(ArrayUtils.bounds_check(x, 4));
        assertFalse(ArrayUtils.bounds_check(x, -1));
        assertArrayEquals(new String[]{"1", "2"}, ArrayUtils.string(new Object[]{1, 2}));
        assertArrayEquals(new Object[]{1, 2, 3}, ArrayUtils.merge(new Object[]{1}, new Object[]{2, 3}));
    }

    // ---------------------------------------------------------- StringUtils

    @Test
    void stringUtilsLines() {
        String t = "a\nb\nc\nd";
        assertArrayEquals(new String[]{"a", "b", "c", "d"}, StringUtils.lines(t));
        assertEquals("b\nc\nd\n", StringUtils.deleteLine(t, 0));
        assertEquals("a\nc\nd\n", StringUtils.deleteLine(t, 1));
        assertEquals("a\nb\nc\n", StringUtils.deleteLine(t, 3));
        assertEquals(t, StringUtils.deleteLine(t, 9));
        assertEquals("a\nX\nc\nd\n", StringUtils.replaceLine(t, 1, "X"));
        assertEquals("a-b", StringUtils.unsplit(new Object[]{"a", "b"}, "-"));
        assertEquals("a\nb\n", StringUtils.linesToText(new Object[]{"a", "b"}));
    }

    @Test
    void splitUntil() {
        assertArrayEquals(new String[]{"a", "b"}, StringArray.split_until("a,b,STOP,c", ",", "STOP"));
        assertArrayEquals(new String[0], StringArray.split_until("STOP,c", ",", "STOP"));
        assertArrayEquals(new String[]{"a", "b"}, StringArray.split_until("a,b", ",", "STOP"), "no match: everything");
        assertArrayEquals(new Object[]{"1", "2"}, StringArray.map(new Object[]{1, 2}, StringArray.str_obj));
        assertArrayEquals(new String[]{"x"}, StringArray.string.apply(new Object[]{"x"}));
    }

    // ---------------------------------------------------------------- Regex

    @Test
    void regex() {
        assertTrue(Regex.match("hello world", "wor"));
        assertFalse(Regex.match("hello", "^world"));
        assertTrue(Regex.match("HELLO", "hello", false));
        assertFalse(Regex.match("HELLO", "hello", true));
        assertTrue(new Regex("a+").match("caaat"));
        assertTrue(new Regex("A").match("a", Pattern.CASE_INSENSITIVE));
        assertTrue(Regex.word().match("lowercase"));
        assertFalse(Regex.word().match("Mixed"));
        assertTrue(Regex.fileName().match("index.html"));
        assertFalse(Regex.fileName().match("dir/index.html"));
        assertEquals("\\A[a-z]*\\.[a-z]*\\z", Regex.FILE_NAME);
    }

    // ---------------------------------------------------------- FileManager

    @Test
    void fileManagerReadsWritesAndLists() throws Exception {
        Path f = tmp.resolve("x.txt");
        FileManager.writeFile(f.toString(), "content\nhere");
        assertEquals("content\nhere", FileManager.fileDataAsString(f.toString()));
        assertEquals("DNE", FileManager.fileDataAsString(tmp.resolve("missing").toString()));
        Files.createFile(tmp.resolve("y.txt"));
        String[] list = FileManager.listFiles(tmp.toString());
        Arrays.sort(list);
        assertEquals(2, list.length);
        assertTrue(list[0].endsWith("x.txt"));
        FileManager.writeFile(tmp.resolve("no/such/dir/z.txt").toString(), "x"); // reported, not thrown
        assertTrue(JBendExtension.log().contains("Error writing file"));
    }

    // ----------------------------------------------------------------- Misc

    static class Sample {
        private String a = "A";
        private int b = 2;
        private String c = "C";
    }

    @Test
    void reflectionHelpers() {
        Sample s = new Sample();
        assertArrayEquals(new String[]{"a", "b", "c"}, Misc.fieldNames(Sample.class));
        assertArrayEquals(new String[]{"a", "b", "c"}, Misc.fieldNames(s));
        assertArrayEquals(new String[]{"a", "c"}, Misc.fieldNames_ignore(Sample.class, new String[]{"b"}));
        assertArrayEquals(new String[]{"b", "c"}, Misc.fieldNames_include(Sample.class, new String[]{"c", "b"}));
        assertArrayEquals(new Object[]{2, "C"}, Misc.fieldValues_include(Sample.class, s, new String[]{"b", "c"}));
        assertArrayEquals(new Object[]{"C"}, Misc.fieldValues_include(Sample.class, s, new String[]{"c"}));
        Misc.setField(Sample.class, s, "c", "changed");
        assertEquals("changed", s.c);
        Misc.setField(Sample.class, s, "nope", "x"); // reported, not thrown
    }
}
