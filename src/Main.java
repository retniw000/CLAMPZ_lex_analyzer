import diagnostics.ClampzError;
import interpreter.Interpreter;
import lexer.Lexer;
import lexer.SymbolTable;
import lexer.Token;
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

        Path path;
        String source;
        try {
            path = SourceFiles.toPath(args[0]);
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
            Parser parser = new Parser(Lexer.forParser(tokens));
            List<Parser.Stmt> statements = parser.parse();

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

    static boolean hasFlag(String[] args, String flag) {
        for (int i = 1; i < args.length; i++) {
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
