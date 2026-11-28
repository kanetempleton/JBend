package com.lang.conf;

import java.util.ArrayList;
import java.util.List;

import com.func.AppDef;
import com.func.ConfFunction;
import com.func.Def;
import com.func.Fed;
import com.func.Func;
import com.lang.conf.ConfToken.Type;

/**
 * Second stage: tokens to a flat program of {@link ConfFunction}s. A block
 * becomes a {@link Def}, its lines become {@link Func}s, and its end becomes a
 * {@link Fed}. Lines outside any block are top-level {@link Func}s.
 */
public class ConfParser {

    public static List<ConfFunction> parse(List<ConfToken> tokens) {
        List<ConfFunction> program = new ArrayList<>();
        boolean inBlock = false;
        List<String> words = new ArrayList<>();
        int lastLine = 0;
        for (ConfToken t : tokens) {
            lastLine = t.line;
            switch (t.type) {
                case APP_ID:
                    program.add(new AppDef(t.text, new String[]{t.text}, t.line));
                    break;
                case BLOCK:
                    if (inBlock)
                        program.add(new Fed("", null, t.line));
                    program.add(new Def(t.text, new String[]{t.text}, t.line));
                    inBlock = true;
                    break;
                case WORD:
                    words.add(t.text);
                    break;
                case NEWLINE:
                    if (!words.isEmpty()) {
                        String name = words.remove(0);
                        program.add(new Func(name, words.toArray(new String[0]), t.line));
                        words.clear();
                    }
                    break;
                case BLANK:
                    if (inBlock) {
                        program.add(new Fed("", null, t.line));
                        inBlock = false;
                    }
                    break;
            }
        }
        if (inBlock)
            program.add(new Fed("", null, lastLine));
        return program;
    }
}
