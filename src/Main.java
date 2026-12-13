import diagnostics.ClampzError;
import interpreter.Interpreter;
import lexer.Lexer;
import lexer.SymbolTable;
import lexer.Token;
import parser.Grammar;
import parser.Parser;
import semantic.SemanticAnalyzer;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

public class Main {

    public static void main(String[] args) {

        // No file? Open the editor
        if (args.length == 0) {
            ClampzIDE.launch();
            return;
        }

        // java Main --grammar : the grammar, FIRST/FOLLOW sets, parsing table and transition diagrams
        if (hasFlag(args, "--grammar")) {
            System.out.print(Grammar.formatAll());
            return;
        }

        Path path;
        String source;
        try {
            path = SourceFiles.toPath(fileArgument(args));
            source = SourceFiles.read(path);
        } catch (IOException e) {
            System.err.println("[File Error] " + e.getMessage());
            return;
        }

        try {
            // Stage 1: Lexical Analysis
            Lexer lexer = new Lexer(source);
            List<Token> tokens = lexer.scanTokens();
            String sourceName = path.getFileName().toString();

            System.out.println("=== CLAMPZ LEXER ===");
            System.out.print(SymbolTable.format(sourceName, tokens));
            try {
                Path written = SymbolTable.write(path.toAbsolutePath().getParent(), sourceName, tokens);
                System.out.println("Symbol table written to " + written);
            } catch (IOException e) {
                System.err.println("[File Error] Could not write " + SymbolTable.FILE_NAME + ": " + e.getMessage());
            }
            List<ClampzError> lexErrors = lexer.getErrors();
            printErrors(lexErrors, source);
            System.out.println("====================");

            // Stage 2: Syntax Analysis
            System.out.println("\n=== CLAMPZ PARSER (AST) ===");
            // The parser reads the symbol table one row (one token) at a time
            Parser parser = new Parser(SymbolTable.reader(tokens));
            boolean tracing = hasFlag(args, "--trace");
            if (tracing) {
                parser.enableTrace();
            }
            List<Parser.Stmt> statements = parser.parse();
            if (tracing) {
                printTrace(parser);
            }

            List<ClampzError> syntaxErrors = ClampzError.withoutKnockOns(lexErrors, parser.getErrors());
            int lexCount = lexErrors.size();
            int parseCount = syntaxErrors.size();

            if (lexCount + parseCount > 0) {
                printErrors(syntaxErrors, source);
                System.err.println("\nSyntax analysis failed: " + count(lexCount + parseCount, "error")
                    + " (" + lexCount + " lexical, " + parseCount + " syntax).");
                System.out.println("===========================");
                return;
            }

            for (int i = 0; i < statements.size(); i++) {
                System.out.println((i + 1) + ". " + statements.get(i).getClass().getSimpleName());
            }

            System.out.println("\nSyntax analysis successful! (0 errors)");
            System.out.println("Total parsed statements: " + statements.size());
            System.out.println("===========================");

            // Stage 3: Semantic Analysis
            System.out.println("\n=== CLAMPZ SEMANTIC ANALYZER ===");
            if (hasFlag(args, "--rules")) {
                System.out.println("Semantic rules (one per syntactic rule):");
                for (SemanticAnalyzer.Rule rule : SemanticAnalyzer.RULES) {
                    System.out.printf("  %-4s %-58s %s%n", rule.id(), rule.syntax(), rule.rule());
                }
                System.out.println();
            }
            SemanticAnalyzer analyzer = new SemanticAnalyzer();
            analyzer.analyze(statements);
            printErrors(analyzer.getErrors(), source);
            printWarnings(analyzer.getWarnings(), source);

            System.out.println("\n--- Symbol Table ---");
            System.out.print(analyzer.getTable().formatTable());
            System.out.println("\n--- Changes in Symbol Table Values ---");
            System.out.print(analyzer.getTable().formatChanges());

            int semanticErrors = analyzer.getErrors().size();
            int warningCount = analyzer.getWarnings().size();
            if (semanticErrors > 0) {
                System.err.println("\nSemantic analysis failed: " + count(semanticErrors, "error") + ", "
                    + count(warningCount, "warning") + ".");
                System.out.println("================================");
                return;
            }
            System.out.println("\nSemantic analysis successful! (0 errors, " + count(warningCount, "warning") + ")");
            System.out.println("================================");

            // Optional: run the program
            if (hasFlag(args, "--run")) {
                System.out.println("\n=== CLAMPZ OUTPUT ===");
                new Interpreter().interpret(statements);
                System.out.println("=====================");
            }

        } catch (Exception e) {
            System.err.println(e.getMessage());
        }
    }

    // Each error with the source line it points at
    static void printErrors(List<ClampzError> errors, String source) {
        for (ClampzError error : errors) {
            System.err.println(error.getMessage());
            String snippet = error.snippet(source);
            if (!snippet.isEmpty()) {
                System.err.println(snippet);
            }
        }
    }

    // Warnings go to standard output: they do not stop the program
    static void printWarnings(List<ClampzError> warnings, String source) {
        for (ClampzError warning : warnings) {
            System.out.println(warning.getMessage());
            String snippet = warning.snippet(source);
            if (!snippet.isEmpty()) {
                System.out.println(snippet);
            }
        }
    }

    // Every token the parser read, in order: its symbol-table row and the grammar rule that matched it.
    // The rule is indented by how deep the recursive descent was at that moment.
    static void printTrace(Parser parser) {
        System.out.println("--- Parse trace: tokens read one at a time from the symbol table ---");
        System.out.printf("%-6s %-5s %-5s %-20s %-20s %s%n", "Step", "Row", "Line", "Token", "Lexeme", "Matched by rule");
        for (Parser.TraceStep step : parser.getTrace()) {
            String lexeme = step.token().lexeme.length() > 18
                ? step.token().lexeme.substring(0, 15) + "..." : step.token().lexeme;
            String rule = step.rule().contains(" ") ? "(" + step.rule() + ")" : "<" + step.rule() + ">";
            System.out.printf("%-6d %-5d %-5d %-20s %-20s %s%s%n", step.step(), step.row(), step.token().line,
                step.token().type, lexeme, "  ".repeat(step.depth()), rule);
        }
        if (parser.isTraceTruncated()) {
            System.out.println("(trace stops here: the program is too long to trace in full)");
        }
        System.out.println();
    }

    // The source file is the first argument that is not a --flag
    static String fileArgument(String[] args) {
        for (String arg : args) {
            if (!arg.startsWith("--")) {
                return arg;
            }
        }
        return args[0];
    }

    static boolean hasFlag(String[] args, String flag) {
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals(flag)) {
                return true;
            }
        }
        return false;
    }

    static String count(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }
}
