package com.lang.conf;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.func.AppDef;
import com.func.ConfFunction;
import com.func.Def;
import com.func.Fed;
import com.func.Func;

/**
 * Third stage: fill in values that come from the environment, so secrets
 * don't have to be written into the config file.
 *
 * <ul>
 * <li>{@code env:NAME} as a whole argument becomes the value of the
 *     environment variable {@code NAME}.</li>
 * <li><code>${NAME}</code> anywhere in an argument is replaced by the variable,
 *     and <code>${NAME:-fallback}</code> uses the fallback when it isn't set.</li>
 * </ul>
 *
 * A variable that is not set and has no fallback is reported in
 * {@link #problems} and becomes an empty string.
 */
public class ConfInterpreter {

    private static final Pattern VAR = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)(?::-([^}]*))?}");

    /** Human-readable problems found while interpreting the last file. */
    public static final List<String> problems = new ArrayList<>();

    public static List<ConfFunction> interpret(List<ConfFunction> program) {
        problems.clear();
        List<ConfFunction> out = new ArrayList<>();
        for (ConfFunction f : program) {
            if (!(f instanceof Func)) {
                out.add(f);
                continue;
            }
            String[] args = f.args().clone();
            for (int i = 0; i < args.length; i++)
                args[i] = expand(args[i], f.line());
            out.add(new Func(f.function_name(), args, f.line()));
        }
        return out;
    }

    /** Read a whole config file's text into an executable program. */
    public static List<ConfFunction> load(String text) {
        return interpret(ConfParser.parse(ConfLexer.lex(text)));
    }

    private static String expand(String arg, int line) {
        if (arg.startsWith("env:") && arg.length() > 4) {
            String v = System.getenv(arg.substring(4));
            if (v == null) {
                problems.add("line " + line + ": environment variable " + arg.substring(4) + " is not set");
                return "";
            }
            return v;
        }
        Matcher m = VAR.matcher(arg);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String v = System.getenv(m.group(1));
            if (v == null)
                v = m.group(2);
            if (v == null) {
                problems.add("line " + line + ": environment variable " + m.group(1) + " is not set");
                v = "";
            }
            m.appendReplacement(b, Matcher.quoteReplacement(v));
        }
        m.appendTail(b);
        return b.toString();
    }

    /** True if the function is a block opening. */
    public static boolean isDef(ConfFunction f) { return f instanceof Def; }
    public static boolean isFed(ConfFunction f) { return f instanceof Fed; }
    public static boolean isAppDef(ConfFunction f) { return f instanceof AppDef; }
}
