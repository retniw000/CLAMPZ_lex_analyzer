package parser;

import lexer.Token;
import lexer.TokenType;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// The CLAMPZ grammar, written exactly as Parser.java parses it.
//
// Every nonterminal is parsed by one method of Parser (see Rule.method), so the grammar,
// its transition diagrams and its LL(1) parsing table all describe the real parser.
// FIRST, FOLLOW and the parsing table are computed here from the productions, not typed in.
public final class Grammar {

    public static final String EPSILON = "\u03b5";
    public static final String END = "$";

    // One production: head -> body. An empty body is the empty string (epsilon).
    public record Production(int number, String head, List<String> body) {
        public String bodyText() {
            return body.isEmpty() ? EPSILON : String.join(" ", body);
        }

        @Override
        public String toString() {
            return "<" + head + "> -> " + bodyText();
        }
    }

    // A nonterminal, the Parser method that parses it, and its productions
    public record Rule(String name, String method, List<Production> productions) { }

    // Two productions competing for the same table cell, and which one the parser uses
    public record Conflict(String nonterminal, String terminal, int chosen, int other, String reason) { }

    // One transition diagram: states 0 (start) .. finalState, and the labelled edges between them.
    // Each production is one path from the start state to the final state.
    public record Edge(int from, int to, String label) { }
    public record Diagram(String nonterminal, int finalState, List<List<Edge>> paths) { }

    public static final List<Rule> RULES = new ArrayList<>();
    public static final List<Production> PRODUCTIONS = new ArrayList<>();
    public static final List<String> TERMINALS = new ArrayList<>();
    public static final Map<String, Set<String>> FIRST = new LinkedHashMap<>();
    public static final Map<String, Set<String>> FOLLOW = new LinkedHashMap<>();
    // TABLE.get(nonterminal).get(terminal) = number of the production to use
    public static final Map<String, Map<String, Integer>> TABLE = new LinkedHashMap<>();
    public static final List<Conflict> CONFLICTS = new ArrayList<>();

    private static final Map<String, Rule> BY_NAME = new LinkedHashMap<>();

    static {
        // ---- Program structure ----
        rule("program", "parse", "<topLevelDeclaration> <program>", "");
        rule("topLevelDeclaration", "topLevelDeclaration",
            "<type> <declarationAfterType>", "void main <functionRest>",
            "<functionDeclaration>", "<classDeclaration>");
        rule("declarationAfterType", "declarationAfterType", "main <functionRest>", "IDENTIFIER <variableRest>");

        // ---- Declarations ----
        rule("type", "type", "int", "float", "bool", "string", "cache");
        rule("variableDeclaration", "variableDeclaration", "<type> IDENTIFIER <variableRest>");
        rule("variableRest", "variableRest", "<limit> <initializer> ;");
        rule("limit", "limit", "limit ( <expression> , <expression> )", "");
        rule("initializer", "initializer", "= <expression>", "");
        rule("functionDeclaration", "functionDeclaration", "func <functionHeader>");
        rule("functionHeader", "functionHeader", "main <functionRest>", "<returnType> <functionName> <functionRest>");
        rule("returnType", "returnType", "void", "<type>");
        rule("functionName", "functionName", "IDENTIFIER", "main");
        rule("functionRest", "functionRest", "( <parameterList> ) <block>");
        rule("parameterList", "parameterList", "<parameter> <moreParameters>", "");
        rule("moreParameters", "moreParameters", ", <parameter> <moreParameters>", "");
        rule("parameter", "parameter", "<type> IDENTIFIER");
        rule("classDeclaration", "classDeclaration", "class IDENTIFIER { <classBody> }");
        rule("classBody", "classBody",
            "<variableDeclaration> <classBody>", "<functionDeclaration> <classBody>", "");

        // ---- Statements ----
        rule("block", "block", "{ <statementList> }");
        rule("statementList", "statementList", "<statement> <statementList>", "");
        rule("statement", "statement",
            "<variableDeclaration>", "<functionDeclaration>", "<classDeclaration>",
            "<printStatement>", "<readStatement>", "<conditionalStatement>", "<forStatement>",
            "<loopControl>", "<returnStatement>", "<snapshotStatement>", "<createStatement>",
            "<persistStatement>", "<destroyStatement>", "<undoStatement>", "<swapStatement>",
            "<watchStatement>", "<identifierStatement>");

        // Output and input
        rule("printStatement", "printStatement", "print ( <expression> ) ;");
        rule("readStatement", "readStatement", "read <readTarget> ;");
        rule("readTarget", "readTarget", "( IDENTIFIER )", "IDENTIFIER");

        // Condition: on (...) { } [on (...) { }]... [on { }]
        rule("conditionalStatement", "conditionalStatement", "on ( <expression> ) <block> <elseBranches>");
        rule("elseBranches", "elseBranches", "on <elseBranch>", "");
        rule("elseBranch", "elseBranch", "( <expression> ) <block> <elseBranches>", "<block>");

        // Iteration
        rule("forStatement", "forStatement", "for ( <forInit> <forCondition> ; <forUpdate> ) <block>");
        rule("forInit", "forInit", "<variableDeclaration>", "IDENTIFIER <assignmentRest>", ";");
        rule("forCondition", "forCondition", "<expression>", "");
        rule("forUpdate", "forUpdate", "IDENTIFIER <updateRest>", "");
        rule("updateRest", "updateRest", "++", "--", "= <expression>");
        rule("loopControl", "loopControl", "stop ;", "skip ;");
        rule("returnStatement", "returnStatement", "return <returnValue> ;");
        rule("returnValue", "returnValue", "<expression>", "");

        // CLAMPZ-specific statements
        rule("snapshotStatement", "snapshotStatement", "snapshot ( IDENTIFIER , STRING_LITERAL ) ;");
        rule("createStatement", "createStatement", "create ( IDENTIFIER , IDENTIFIER ) ;");
        rule("persistStatement", "persistStatement", "persist ( IDENTIFIER ) ;");
        rule("destroyStatement", "destroyStatement", "destroy ( <destroyTarget> ) ;");
        rule("destroyTarget", "destroyTarget", "IDENTIFIER", "");
        rule("undoStatement", "undoStatement", "undo ( IDENTIFIER ) ;");
        rule("swapStatement", "swapStatement", "swap <swapPair> ;");
        rule("swapPair", "swapPair", "( IDENTIFIER , IDENTIFIER )", "IDENTIFIER , IDENTIFIER");
        rule("watchStatement", "watchStatement", "watch <watchTarget> <block>");
        rule("watchTarget", "watchTarget", "( IDENTIFIER )", "IDENTIFIER");

        // Assignment, function call and member access, all starting with a name
        rule("identifierStatement", "identifierStatement", "IDENTIFIER <identifierRest>");
        rule("identifierRest", "identifierRest",
            "<assignmentRest>", "( <arguments> ) ;", ". IDENTIFIER <memberRest>");
        rule("assignmentRest", "assignmentRest", "= <expression> ;", "++ ;", "-- ;");
        rule("memberRest", "memberRest",
            ". IDENTIFIER <memberRest>", "( <arguments> ) <methodCallRest>", "= <expression> ;");
        rule("methodCallRest", "methodCallRest", ";", ". IDENTIFIER <memberRest>");

        // ---- Expressions, lowest precedence first ----
        // The *Tail rules are the loops inside the method of the same name (left recursion removed)
        rule("expression", "expression", "<logicalOr>");
        rule("logicalOr", "logicalOr", "<logicalAnd> <logicalOrTail>");
        rule("logicalOrTail", "logicalOr", "|| <logicalAnd> <logicalOrTail>", "");
        rule("logicalAnd", "logicalAnd", "<equality> <logicalAndTail>");
        rule("logicalAndTail", "logicalAnd", "&& <equality> <logicalAndTail>", "");
        rule("equality", "equality", "<comparison> <equalityTail>");
        rule("equalityTail", "equality", "== <comparison> <equalityTail>", "!= <comparison> <equalityTail>", "");
        rule("comparison", "comparison", "<term> <comparisonTail>");
        rule("comparisonTail", "comparison",
            "> <term> <comparisonTail>", ">= <term> <comparisonTail>",
            "< <term> <comparisonTail>", "<= <term> <comparisonTail>", "");
        rule("term", "term", "<factor> <termTail>");
        rule("termTail", "term", "+ <factor> <termTail>", "- <factor> <termTail>", "");
        rule("factor", "factor", "<power> <factorTail>");
        rule("factorTail", "factor",
            "* <power> <factorTail>", "/ <power> <factorTail>", "% <power> <factorTail>", "");
        rule("power", "power", "<unary> <powerTail>");
        rule("powerTail", "power", "^ <unary> <powerTail>", "");
        rule("unary", "unary", "! <unary>", "- <unary>", "<primary>");
        rule("primary", "primary",
            "BOOL_LITERAL", "INTEGER", "FLOAT_LITERAL", "STRING_LITERAL",
            "( <expression> )", "IDENTIFIER <callSuffix> <memberAccess>");
        rule("callSuffix", "callSuffix", "( <arguments> )", "");
        rule("memberAccess", "memberAccess", ". IDENTIFIER <callSuffix> <memberAccess>", "");
        rule("arguments", "arguments", "<expression> <moreArguments>", "");
        rule("moreArguments", "moreArguments", ", <expression> <moreArguments>", "");

        collectTerminals();
        computeFirst();
        computeFollow();
        buildTable();
    }

    private Grammar() { }

    // ---------------------------------------------------------------------
    // Lookups
    // ---------------------------------------------------------------------

    // Nonterminals are written <name>; the terminals '<' and '<=' are not
    public static boolean isNonterminal(String symbol) {
        return symbol.length() > 2 && symbol.startsWith("<") && symbol.endsWith(">");
    }

    public static Rule rule(String nonterminal) {
        return BY_NAME.get(nonterminal);
    }

    public static Production production(int number) {
        return PRODUCTIONS.get(number - 1);
    }

    // The grammar terminal a token stands for: keywords by their full name, punctuation as written,
    // and names and constants by their token class
    public static String terminalOf(Token token) {
        return switch (token.type) {
            case EOF -> END;
            case IDENTIFIER, INTEGER, FLOAT_LITERAL, STRING_LITERAL, BOOL_LITERAL, CHAR_LITERAL -> token.type.name();
            case LIMIT -> "limit";
            case SNAPSHOT -> "snapshot";
            case PERSIST -> "persist";
            case DESTROY -> "destroy";
            default -> token.lexeme;
        };
    }

    // ---------------------------------------------------------------------
    // Building the grammar
    // ---------------------------------------------------------------------

    private static void rule(String name, String method, String... alternatives) {
        List<Production> productions = new ArrayList<>();
        for (String alternative : alternatives) {
            List<String> body = alternative.isEmpty() ? List.of() : List.of(alternative.trim().split(" +"));
            Production production = new Production(PRODUCTIONS.size() + 1, name, body);
            PRODUCTIONS.add(production);
            productions.add(production);
        }
        Rule rule = new Rule(name, method, productions);
        RULES.add(rule);
        BY_NAME.put(name, rule);
    }

    private static String strip(String nonterminal) {
        return nonterminal.substring(1, nonterminal.length() - 1);
    }

    private static void collectTerminals() {
        Set<String> seen = new LinkedHashSet<>();
        for (Production p : PRODUCTIONS) {
            for (String symbol : p.body()) {
                if (!isNonterminal(symbol)) {
                    seen.add(symbol);
                } else if (!BY_NAME.containsKey(strip(symbol))) {
                    throw new IllegalStateException("Grammar uses <" + strip(symbol) + "> but never defines it");
                }
            }
        }
        TERMINALS.addAll(seen);
        TERMINALS.add(END);
    }

    // FIRST of a sequence of symbols; contains EPSILON if the whole sequence can be empty
    public static Set<String> firstOf(List<String> symbols) {
        Set<String> result = new LinkedHashSet<>();
        for (String symbol : symbols) {
            if (!isNonterminal(symbol)) {
                result.add(symbol);
                return result;
            }
            Set<String> first = FIRST.get(strip(symbol));
            for (String terminal : first) {
                if (!terminal.equals(EPSILON)) {
                    result.add(terminal);
                }
            }
            if (!first.contains(EPSILON)) {
                return result;
            }
        }
        result.add(EPSILON);
        return result;
    }

    private static void computeFirst() {
        for (Rule rule : RULES) {
            FIRST.put(rule.name(), new LinkedHashSet<>());
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Production p : PRODUCTIONS) {
                changed |= FIRST.get(p.head()).addAll(firstOf(p.body()));
            }
        }
    }

    private static void computeFollow() {
        for (Rule rule : RULES) {
            FOLLOW.put(rule.name(), new LinkedHashSet<>());
        }
        FOLLOW.get(RULES.get(0).name()).add(END);
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Production p : PRODUCTIONS) {
                List<String> body = p.body();
                for (int i = 0; i < body.size(); i++) {
                    if (!isNonterminal(body.get(i))) {
                        continue;
                    }
                    Set<String> follow = FOLLOW.get(strip(body.get(i)));
                    Set<String> rest = firstOf(body.subList(i + 1, body.size()));
                    for (String terminal : rest) {
                        if (!terminal.equals(EPSILON)) {
                            changed |= follow.add(terminal);
                        }
                    }
                    if (rest.contains(EPSILON)) {
                        changed |= follow.addAll(FOLLOW.get(p.head()));
                    }
                }
            }
        }
    }

    // M[A, a] = A -> alpha  for every a in FIRST(alpha), and for every a in FOLLOW(A) if alpha can be empty
    private static void buildTable() {
        for (Rule rule : RULES) {
            TABLE.put(rule.name(), new LinkedHashMap<>());
        }
        for (Production p : PRODUCTIONS) {
            Set<String> first = firstOf(p.body());
            for (String terminal : first) {
                if (!terminal.equals(EPSILON)) {
                    put(p, terminal);
                }
            }
            if (first.contains(EPSILON)) {
                for (String terminal : FOLLOW.get(p.head())) {
                    put(p, terminal);
                }
            }
        }
    }

    private static void put(Production p, String terminal) {
        Map<String, Integer> row = TABLE.get(p.head());
        Integer existing = row.get(terminal);
        if (existing == null || existing == p.number()) {
            row.put(terminal, p.number());
            return;
        }
        // Two productions for one cell. Like the parser (and like the classic dangling else),
        // keep the production that reads the token over the one that derives nothing.
        Production old = production(existing);
        Production chosen = old.body().isEmpty() ? p : old;
        Production other = chosen == p ? old : p;
        row.put(terminal, chosen.number());
        CONFLICTS.add(new Conflict(p.head(), terminal, chosen.number(), other.number(),
            "'" + terminal + "' is read by P" + chosen.number() + " (" + chosen.bodyText()
                + ") rather than ending <" + p.head() + "> with P" + other.number() + " ("
                + other.bodyText() + "), the same choice the parser makes."));
    }

    // ---------------------------------------------------------------------
    // Transition diagrams
    // ---------------------------------------------------------------------

    // One diagram per nonterminal. State 0 is the start state, the last state is the final state,
    // and every production is a path between them with one edge per symbol (an epsilon edge if empty).
    public static Diagram diagram(String nonterminal) {
        Rule rule = BY_NAME.get(nonterminal);
        int states = 1;
        for (Production p : rule.productions()) {
            states += Math.max(0, p.body().size() - 1);
        }
        int finalState = states;
        List<List<Edge>> paths = new ArrayList<>();
        int next = 1;
        for (Production p : rule.productions()) {
            List<Edge> path = new ArrayList<>();
            List<String> body = p.body().isEmpty() ? List.of(EPSILON) : p.body();
            int from = 0;
            for (int i = 0; i < body.size(); i++) {
                int to = i == body.size() - 1 ? finalState : next++;
                path.add(new Edge(from, to, body.get(i)));
                from = to;
            }
            paths.add(path);
        }
        return new Diagram(nonterminal, finalState, paths);
    }

    // ---------------------------------------------------------------------
    // Table-driven check: parses a token list using only the parsing table and a stack.
    // Used to verify that the table describes the same language as the recursive-descent parser.
    // Returns null if the tokens are accepted, otherwise a description of the first mismatch.
    // ---------------------------------------------------------------------

    public static String check(List<Token> tokens) {
        Deque<String> stack = new ArrayDeque<>();
        stack.push(END);
        stack.push("<" + RULES.get(0).name() + ">");
        int i = 0;
        while (true) {
            Token token = tokens.get(Math.min(i, tokens.size() - 1));
            String terminal = terminalOf(token);
            String top = stack.pop();
            if (!isNonterminal(top)) {
                if (!top.equals(terminal)) {
                    return "Line " + token.line + ": expected '" + top + "' but found '" + terminal + "'";
                }
                if (top.equals(END)) {
                    return null;
                }
                i++;
                continue;
            }
            Integer number = TABLE.get(strip(top)).get(terminal);
            if (number == null) {
                return "Line " + token.line + ": no entry M[" + top + ", " + terminal + "]";
            }
            List<String> body = production(number).body();
            for (int k = body.size() - 1; k >= 0; k--) {
                stack.push(body.get(k));
            }
        }
    }

    // ---------------------------------------------------------------------
    // Plain-text versions, for the terminal and the saved report
    // ---------------------------------------------------------------------

    public static String formatProductions() {
        StringBuilder out = new StringBuilder();
        for (Rule rule : RULES) {
            String head = "<" + rule.name() + ">";
            for (int i = 0; i < rule.productions().size(); i++) {
                Production p = rule.productions().get(i);
                out.append(String.format("P%-4d %-24s %s %s%n", p.number(), i == 0 ? head : "",
                    i == 0 ? "->" : " |", p.bodyText()));
            }
        }
        return out.toString();
    }

    public static String formatFirstFollow() {
        StringBuilder out = new StringBuilder();
        out.append(String.format("%-24s %-60s %s%n", "Nonterminal", "FIRST", "FOLLOW"));
        for (Rule rule : RULES) {
            out.append(String.format("%-24s %-60s %s%n", "<" + rule.name() + ">",
                "{ " + String.join(", ", FIRST.get(rule.name())) + " }",
                "{ " + String.join(", ", FOLLOW.get(rule.name())) + " }"));
        }
        return out.toString();
    }

    // The table, one line per nonterminal: terminal -> production number
    public static String formatTable() {
        StringBuilder out = new StringBuilder();
        for (Rule rule : RULES) {
            StringBuilder row = new StringBuilder();
            for (String terminal : TERMINALS) {
                Integer number = TABLE.get(rule.name()).get(terminal);
                if (number != null) {
                    row.append(row.length() == 0 ? "" : "  ").append(terminal).append(" -> P").append(number);
                }
            }
            out.append(String.format("M[%-22s] %s%n", "<" + rule.name() + ">", row));
        }
        if (!CONFLICTS.isEmpty()) {
            out.append("\nConflicts resolved:\n");
            for (Conflict c : CONFLICTS) {
                out.append("  M[<").append(c.nonterminal()).append(">, ").append(c.terminal()).append("]: ")
                    .append(c.reason()).append("\n");
            }
        }
        return out.toString();
    }

    public static String formatDiagrams() {
        StringBuilder out = new StringBuilder();
        for (Rule rule : RULES) {
            Diagram d = diagram(rule.name());
            out.append("<").append(rule.name()).append(">   (parsed by ").append(rule.method()).append("())\n");
            for (List<Edge> path : d.paths()) {
                StringBuilder line = new StringBuilder("  (0)");
                for (Edge e : path) {
                    line.append(" --").append(e.label()).append("--> ")
                        .append(e.to() == d.finalState() ? "((" + e.to() + "))" : "(" + e.to() + ")");
                }
                out.append(line).append("\n");
            }
            out.append("\n");
        }
        return out.toString();
    }

    // Plain text for the terminal: the Windows console cannot show the epsilon sign, so it is spelled out
    public static String formatAll() {
        return formatAllWithEpsilon().replace(EPSILON, "epsilon");
    }

    private static String formatAllWithEpsilon() {
        return "CLAMPZ GRAMMAR (" + RULES.size() + " nonterminals, " + PRODUCTIONS.size() + " productions, "
            + (TERMINALS.size() - 1) + " terminals)\n\n"
            + "PRODUCTIONS\n" + formatProductions()
            + "\nFIRST AND FOLLOW SETS\n" + formatFirstFollow()
            + "\nLL(1) PARSING TABLE\n" + formatTable()
            + "\nTRANSITION DIAGRAMS  ((n) = state, ((n)) = final state)\n" + formatDiagrams();
    }
}
