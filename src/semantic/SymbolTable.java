package semantic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Nested scopes of symbols, every symbol ever declared, and a log of each change to a value
public class SymbolTable {

    public static final class Scope {
        public final String name;
        public final Scope parent;
        public final Map<String, Symbol> symbols = new LinkedHashMap<>();

        Scope(String name, Scope parent) {
            this.name = name;
            this.parent = parent;
        }
    }

    // One change to a value in the table, in program order
    public record Change(int line, String target, String before, String after, String reason) { }

    public final Scope global = new Scope("global", null);
    private Scope current = global;

    // Every symbol in declaration order, kept after its scope closes, for the final table
    public final List<Symbol> all = new ArrayList<>();
    public final List<Change> changes = new ArrayList<>();

    public Scope current() {
        return current;
    }

    public void push(String name) {
        current = new Scope(name, current);
    }

    public Scope pop() {
        Scope closed = current;
        current = current.parent;
        return closed;
    }

    public void define(Symbol symbol) {
        current.symbols.put(symbol.name, symbol);
        all.add(symbol);
    }

    // Innermost declaration visible from the current scope, or null
    public Symbol lookup(String name) {
        for (Scope s = current; s != null; s = s.parent) {
            Symbol symbol = s.symbols.get(name);
            if (symbol != null) {
                return symbol;
            }
        }
        return null;
    }

    public Symbol lookupLocal(String name) {
        return current.symbols.get(name);
    }

    // Name of the scope new symbols go into, e.g. "main" or "main > for"
    public String scopeName() {
        List<String> names = new ArrayList<>();
        for (Scope s = current; s != null && s != global; s = s.parent) {
            names.add(0, s.name);
        }
        return names.isEmpty() ? "global" : String.join(" > ", names);
    }

    // Before/After show unknown values as just "?"; the reason column says why
    public void logChange(int line, String target, Object before, Object after, String reason) {
        changes.add(new Change(line, target, before == null ? "-" : Value.showShort(before), Value.showShort(after),
            reason));
    }

    // ---------- Text output ----------

    private static final String ROW = "%-4s %-15s %-10s %-9s %-20s %-5s %-11s %-5s %s%n";

    public String formatTable() {
        StringBuilder out = new StringBuilder();
        String rule = "-".repeat(110) + "\n";
        out.append(rule);
        out.append(String.format(ROW, "No.", "Name", "Kind", "Type", "Scope", "Line", "Limit", "Used", "Value"));
        out.append(rule);
        int n = 0;
        for (Symbol s : all) {
            out.append(String.format(ROW, ++n, cut(s.name, 15), s.kindText(), cut(s.type.toString(), 9),
                cut(s.scope, 20), s.declaredAt.line, s.limitText(), s.used || s.called ? "yes" : "no", s.valueText()));
        }
        out.append(rule);
        return out.toString();
    }

    public String formatChanges() {
        StringBuilder out = new StringBuilder();
        String rule = "-".repeat(110) + "\n";
        out.append(rule);
        out.append(String.format("%-6s %-18s %-20s %-20s %s%n", "Line", "Symbol", "Before", "After", "Reason"));
        out.append(rule);
        for (Change c : changes) {
            out.append(String.format("%-6d %-18s %-20s %-20s %s%n",
                c.line(), cut(c.target(), 18), cut(c.before(), 20), cut(c.after(), 20), c.reason()));
        }
        out.append(rule);
        return out.toString();
    }

    private static String cut(String text, int width) {
        return text.length() <= width ? text : text.substring(0, width - 2) + "..";
    }
}
