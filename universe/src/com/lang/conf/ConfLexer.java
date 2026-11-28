package com.lang.conf;

import java.util.ArrayList;
import java.util.List;

import com.lang.conf.ConfToken.Type;

/**
 * First stage of reading {@code application.conf}: text to tokens.
 *
 * <p>Rules: {@code #} starts a comment when it begins a line or follows
 * whitespace. Words are separated by spaces or tabs. A word in double quotes
 * may contain spaces and {@code #}. A line that is a single word ending in
 * {@code :} opens a block. {@code app-id:name} names the application. A blank
 * line ends the current block.</p>
 */
public class ConfLexer {

    public static List<ConfToken> lex(String text) {
        List<ConfToken> out = new ArrayList<>();
        String[] lines = text.replace("\r", "").split("\n", -1);
        for (int n = 0; n < lines.length; n++) {
            List<String> words = words(lines[n]);
            int line = n + 1;
            if (words.isEmpty()) {
                // a comment-only line is not a blank line: it doesn't end a block
                if (lines[n].trim().isEmpty())
                    out.add(new ConfToken(Type.BLANK, "", line));
                continue;
            }
            String first = words.get(0);
            if (words.size() == 1 && first.startsWith("app-id:") && first.length() > 7) {
                out.add(new ConfToken(Type.APP_ID, first.substring(7), line));
            } else if (words.size() == 1 && first.endsWith(":") && first.length() > 1 && !first.contains("://")) {
                out.add(new ConfToken(Type.BLOCK, first.substring(0, first.length() - 1), line));
            } else {
                for (String w : words)
                    out.add(new ConfToken(Type.WORD, w, line));
            }
            out.add(new ConfToken(Type.NEWLINE, "", line));
        }
        return out;
    }

    private static List<String> words(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false, has = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (quoted) {
                if (ch == '"')
                    quoted = false;
                else
                    cur.append(ch);
            } else if (ch == '"') {
                quoted = true;
                has = true;
            } else if (ch == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                break;
            } else if (ch == ' ' || ch == '\t') {
                if (has || cur.length() > 0)
                    out.add(cur.toString());
                cur.setLength(0);
                has = false;
            } else {
                cur.append(ch);
            }
        }
        if (has || cur.length() > 0)
            out.add(cur.toString());
        return out;
    }
}
