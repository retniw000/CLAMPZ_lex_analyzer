package diagnostics;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// A lexical or syntax error with its exact position in the source,
// shared by the lexer and the parser so both report errors the same way
public class ClampzError extends RuntimeException {

    public enum Stage { LEXER, PARSE, SEMANTIC, WARNING }

    public final Stage stage;
    public final int line;
    public final int column;
    public final String detail;

    public ClampzError(Stage stage, int line, int column, String detail) {
        super(format(stage, line, column, detail));
        this.stage = stage;
        this.line = line;
        this.column = column;
        this.detail = detail;
    }

    // Same error with an extra sentence, such as a "Did you mean ...?" hint
    public ClampzError withHint(String hint) {
        return new ClampzError(stage, line, column, detail + " " + hint);
    }

    // Parse errors that are only side effects of lexical errors are dropped, so the
    // programmer sees the real cause once: errors on a line that already has a lexical
    // error, and everything after an unterminated string or comment (which swallows the rest of the file)
    public static List<ClampzError> withoutKnockOns(List<ClampzError> lexErrors, List<ClampzError> parseErrors) {
        Set<Integer> badLines = new HashSet<>();
        int swallowedFrom = Integer.MAX_VALUE;
        for (ClampzError e : lexErrors) {
            badLines.add(e.line);
            // An unterminated string or block comment swallows the rest of the file
            if (e.detail.contains("Unterminated string") || e.detail.contains("Unterminated block comment")) {
                swallowedFrom = Math.min(swallowedFrom, e.line);
            }
        }
        List<ClampzError> kept = new ArrayList<>();
        for (ClampzError e : parseErrors) {
            if (!badLines.contains(e.line) && e.line < swallowedFrom) {
                kept.add(e);
            }
        }
        return kept;
    }

    private static String format(Stage stage, int line, int column, String detail) {
        String label = switch (stage) {
            case LEXER -> "Lexer Error";
            case PARSE -> "Parse Error";
            case SEMANTIC -> "Semantic Error";
            case WARNING -> "Warning";
        };
        return "[" + label + "] Line " + line + ", Col " + column + ": " + detail;
    }

    // The offending source line with a caret under the error, e.g.
    //    4 |     int x = 1
    //      |              ^
    public String snippet(String source) {
        String[] lines = source.split("\r?\n", -1);
        if (line < 1 || line > lines.length) {
            return "";
        }
        String text = lines[line - 1].replace('\t', ' ');
        String number = String.valueOf(line);
        String gutter = " ".repeat(number.length());
        int caret = Math.max(1, Math.min(column, text.length() + 1));
        return "  " + number + " | " + text + "\n"
             + "  " + gutter + " | " + " ".repeat(caret - 1) + "^";
    }
}
