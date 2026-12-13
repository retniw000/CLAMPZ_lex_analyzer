package parser;

import diagnostics.ClampzError;
import lexer.SymbolTable;
import lexer.Token;
import lexer.TokenType;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

// Recursive-descent parser for CLAMPZ.
//
// Every nonterminal of the grammar (Grammar.java) is parsed by the method of the same name,
// which calls the methods of the nonterminals on its right-hand side. One token of lookahead
// is enough to choose every alternative, so the grammar is LL(1) and has a parsing table.
//
// Input comes from the lexer's symbol table, read one row (one token) at a time, only when
// the parser needs the next token.
public class Parser {

    // =========================================================================
    // 1. FIELDS & ENTRY POINT
    // =========================================================================

    // Stop collecting after this many errors; later ones are usually knock-on effects
    private static final int MAX_ERRORS = 25;

    // Longest parse trace kept, so a huge program can't use up memory
    private static final int MAX_TRACE = 20_000;

    // Where the tokens come from: the symbol table, one row at a time
    private final SymbolTable.Reader input;

    // Tokens read from the symbol table so far, and the table row each one came from
    private final List<Token> tokens = new ArrayList<>();
    private final List<Integer> rows = new ArrayList<>();
    private int current = 0;

    // Every syntax error found. The parser recovers after each one (panic mode)
    // so a single run reports all the mistakes in the program, not just the first.
    private final List<ClampzError> errors = new ArrayList<>();

    // The function being parsed, used to check 'return' statements; name is null outside functions
    private Token currentFunctionName;
    private Token currentReturnType;
    private boolean insideClass;

    // The first top-level main seen, recorded as soon as its header parses,
    // so a mistake inside main's body doesn't also cause a "no main" error
    private Token mainHeader;

    // One step per token matched: which table row it came from and which grammar rule matched it.
    // Null unless enableTrace() was called.
    private List<TraceStep> trace;
    private boolean traceTruncated;

    // depth = how many rule methods were active (how deep the recursive descent was)
    public record TraceStep(int step, int row, Token token, String rule, int depth) { }

    public Parser(SymbolTable.Reader input) {
        this.input = input;
    }

    // Parse the tokens of a symbol table
    public Parser(List<Token> tokens) {
        this(SymbolTable.reader(tokens));
    }

    public List<ClampzError> getErrors() {
        return errors;
    }

    // Record a trace step for every token the parser matches
    public void enableTrace() {
        trace = new ArrayList<>();
    }

    public List<TraceStep> getTrace() {
        return trace == null ? List.of() : trace;
    }

    // True if the program was longer than MAX_TRACE tokens and the trace stops early
    public boolean isTraceTruncated() {
        return traceTruncated;
    }

    // <program> -> <topLevelDeclaration> <program> | (empty)
    // Like C, a program needs exactly one main function, and only declarations
    // (variables, classes, functions) may appear outside it.
    // Returns every statement that parsed; check getErrors() for the ones that did not.
    public List<Stmt> parse() {
        List<Stmt> statements = new ArrayList<>();
        FunctionDecl main = null;

        while (!isAtEnd() && errors.size() < MAX_ERRORS) {
            int start = current;
            try {
                Stmt stmt = topLevelDeclaration();

                if (stmt instanceof FunctionDecl && ((FunctionDecl) stmt).name.type == TokenType.MAIN) {
                    FunctionDecl function = (FunctionDecl) stmt;
                    if (main != null) {
                        report(error(function.name, "Only one 'main' function is allowed (the first is on line "
                            + main.name.line + ")."));
                    } else {
                        main = function;
                    }
                    if (!function.parameters.isEmpty()) {
                        report(error(function.name, "'main' cannot take parameters."));
                    }
                }

                statements.add(stmt);
            } catch (ClampzError e) {
                report(withKeywordHint(e, start));
                synchronize(start, true);
            }
        }

        if (mainHeader == null && errors.size() < MAX_ERRORS) {
            Token end = peek();
            report(new ClampzError(ClampzError.Stage.PARSE, end.line, end.column,
                "The program has no 'main' function. Add one, for example: int main() { ... }"));
        }

        return statements;
    }

    // <topLevelDeclaration> -> <type> <declarationAfterType> | void main <functionRest>
    //                        | <functionDeclaration> | <classDeclaration>
    private Stmt topLevelDeclaration() {
        if (checkType()) {
            return declarationAfterType(type());
        }

        if (check(TokenType.VOID)) {
            Token returnType = advance();
            Token name = consume(TokenType.MAIN, "Outside 'func', only main can be written as 'void main()'. "
                + "Declare other functions as 'func void name()'.");
            return functionRest(returnType, name);
        }

        if (check(TokenType.FUNC)) {
            return functionDeclaration();
        }

        if (check(TokenType.CLASS)) {
            return classDeclaration();
        }

        throw error(peek(), "Only declarations (variables, classes and functions) are allowed outside main. "
            + "Move this statement inside main().");
    }

    // <declarationAfterType> -> main <functionRest> | IDENTIFIER <variableRest>
    // (int main() { ... } is the C-style way to write func int main() { ... })
    private Stmt declarationAfterType(Token type) {
        if (check(TokenType.MAIN)) {
            return functionRest(type, advance());
        }
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");
        return variableRest(type, name);
    }

    // =========================================================================
    // 2. AST NODE DEFINITIONS (STATEMENTS & EXPRESSIONS)
    // =========================================================================

    public interface Stmt {
    }

    public interface Expr {
    }

    // --- Core Statements ---

    public static class VarDeclaration implements Stmt {
        public final Token type;
        public final Token name;
        public final Expr minLimit;
        public final Expr maxLimit;
        public final Expr initializer;

        public VarDeclaration(Token type, Token name, Expr initializer) {
            this(type, name, null, null, initializer);
        }

        public VarDeclaration(Token type, Token name, Expr minLimit, Expr maxLimit, Expr initializer) {
            this.type = type;
            this.name = name;
            this.minLimit = minLimit;
            this.maxLimit = maxLimit;
            this.initializer = initializer;
        }
    }

    public static class Assignment implements Stmt {
        public final Token name;
        public final Expr value;

        public Assignment(Token name, Expr value) {
            this.name = name;
            this.value = value;
        }
    }

    public static class Increment implements Stmt {
        public final Token name;
        public final int amount;

        public Increment(Token name, int amount) {
            this.name = name;
            this.amount = amount;
        }
    }

    public static class ReadStatement implements Stmt {
        public final Token name;

        public ReadStatement(Token name) {
            this.name = name;
        }
    }

    public static class PrintStatement implements Stmt {
        public final Expr expression;

        public PrintStatement(Expr expression) {
            this.expression = expression;
        }
    }

    // --- Control Flow Statements ---

    public static class Conditional implements Stmt {
        public final List<Branch> branches;

        public Conditional(List<Branch> branches) {
            this.branches = branches;
        }
    }

    public static class Branch {
        // Null condition represents an else branch
        public final Expr condition;
        public final List<Stmt> statements;

        public Branch(Expr condition, List<Stmt> statements) {
            this.condition = condition;
            this.statements = statements;
        }
    }

    public static class ForLoop implements Stmt {
        public final Stmt initializer;
        public final Expr condition;
        public final Stmt increment;
        public final List<Stmt> body;

        public ForLoop(Stmt initializer, Expr condition, Stmt increment, List<Stmt> body) {
            this.initializer = initializer;
            this.condition = condition;
            this.increment = increment;
            this.body = body;
        }
    }

    public static class LoopControl implements Stmt {
        public final Token keyword; // 'stop' or 'skip', for error positions
        public final boolean shouldStop;

        public LoopControl(Token keyword, boolean shouldStop) {
            this.keyword = keyword;
            this.shouldStop = shouldStop;
        }
    }

    // obj.method(args);  used as a statement
    public static class MethodCallStatement implements Stmt {
        public final MethodCallExpr call;

        public MethodCallStatement(MethodCallExpr call) {
            this.call = call;
        }
    }

    // --- Function Statements ---

    public static class Parameter {
        public final Token type;
        public final Token name;

        public Parameter(Token type, Token name) {
            this.type = type;
            this.name = name;
        }
    }

    public static class FunctionDecl implements Stmt {
        public final Token returnType;
        public final Token name;
        public final List<Parameter> parameters;
        public final List<Stmt> body;

        public FunctionDecl(Token returnType, Token name, List<Parameter> parameters, List<Stmt> body) {
            this.returnType = returnType;
            this.name = name;
            this.parameters = parameters;
            this.body = body;
        }
    }

    // return;  or  return expression;
    public static class ReturnStatement implements Stmt {
        public final Token keyword;
        public final Expr value; // Null for a bare 'return;'

        public ReturnStatement(Token keyword, Expr value) {
            this.keyword = keyword;
            this.value = value;
        }
    }

    public static class CallStatement implements Stmt {
        public final CallExpr call;

        public CallStatement(CallExpr call) {
            this.call = call;
        }
    }
    // --- CLAMPZ State & Lifecycle Statements ---

    public static class SnapshotStatement implements Stmt {
        public final Token target;
        public final Token label;

        public SnapshotStatement(Token target, Token label) {
            this.target = target;
            this.label = label;
        }
    }

    public static class UndoStatement implements Stmt {
        public final Token target;

        public UndoStatement(Token target) {
            this.target = target;

        }
    }

    public static class SwapStatement implements Stmt {
        public final Token first;
        public final Token second;

        public SwapStatement(Token first, Token second) {
            this.first = first;
            this.second = second;
        }
    }

    public static class WatchStatement implements Stmt {
        public final Token target;
        public final List<Stmt> body;

        public WatchStatement(Token target, List<Stmt> body) {
            this.target = target;
            this.body = body;
        }
    }

    // --- Expressions ---

    public static class Binary implements Expr {
        public final Expr left;
        public final Token operator;
        public final Expr right;

        public Binary(Expr left, Token operator, Expr right) {
            this.left = left;
            this.operator = operator;
            this.right = right;
        }
    }

    public static class Unary implements Expr {
        public final Token operator;
        public final Expr right;

        public Unary(Token operator, Expr right) {
            this.operator = operator;
            this.right = right;
        }
    }

    public static class Grouping implements Expr {
        public final Expr expression;

        public Grouping(Expr expression) {
            this.expression = expression;
        }
    }

    public static class Literal implements Expr {
        public final Token value;

        public Literal(Token value) {
            this.value = value;
        }
    }

    public static class Variable implements Expr {
        public final Token name;

        public Variable(Token name) {
            this.name = name;
        }
    }

    public static class CallExpr implements Expr {
        public final Token callee;
        public final List<Expr> arguments;

        public CallExpr(Token callee, List<Expr> arguments) {
            this.callee = callee;
            this.arguments = arguments;
        }
    }

    public static class GetExpr implements Expr {
        public final Expr object;
        public final Token name;

        public GetExpr(Expr object, Token name) {
            this.object = object;
            this.name = name;
        }
    }

    public static class MethodCallExpr implements Expr {
        public final Expr object;
        public final Token method;
        public final List<Expr> arguments;

        public MethodCallExpr(Expr object, Token method, List<Expr> arguments) {
            this.object = object;
            this.method = method;
            this.arguments = arguments;
        }
    }

    // --- OOP & Memory Lifecycle Statements ---

    public static class ClassDecl implements Stmt {
        public final Token name;
        public final List<VarDeclaration> fields;
        public final List<FunctionDecl> methods;

        public ClassDecl(Token name, List<VarDeclaration> fields, List<FunctionDecl> methods) {
            this.name = name;
            this.fields = fields;
            this.methods = methods;
        }
    }

    public static class CreateStatement implements Stmt {
        public final Token className;
        public final Token instanceName;

        public CreateStatement(Token className, Token instanceName) {
            this.className = className;
            this.instanceName = instanceName;
        }
    }

    public static class PersistStatement implements Stmt {
        public final Token target;

        public PersistStatement(Token target) {
            this.target = target;
        }
    }

    public static class DestroyStatement implements Stmt {
        public final Token target; // Null when destroy() is empty (global wipe)

        public DestroyStatement(Token target) {
            this.target = target;
        }
    }

    public static class FieldAssignment implements Stmt {
        public final Expr object;
        public final Token field;
        public final Expr value;

        public FieldAssignment(Expr object, Token field, Expr value) {
            this.object = object;
            this.field = field;
            this.value = value;
        }
    }

    // =========================================================================
    // 3. STATEMENT PARSERS (one method per nonterminal of the grammar)
    // =========================================================================

    // <statement> -> <variableDeclaration> | <functionDeclaration> | <classDeclaration>
    //   | <printStatement> | <readStatement> | <conditionalStatement> | <forStatement>
    //   | <loopControl> | <returnStatement> | <snapshotStatement> | <createStatement>
    //   | <persistStatement> | <destroyStatement> | <undoStatement> | <swapStatement>
    //   | <watchStatement> | <identifierStatement>
    // The next token alone picks the alternative: this switch is the <statement> row of the parsing table.
    private Stmt statement() {
        switch (peek().type) {
            case INT: case FLOAT: case BOOL: case STRING: case CACHE:
                return variableDeclaration();
            case FUNC:
                return functionDeclaration();
            case CLASS:
                return classDeclaration();
            case PRINT:
                return printStatement();
            case READ:
                return readStatement();
            case ON:
                return conditionalStatement();
            case FOR:
                return forStatement();
            case STOP: case SKIP:
                return loopControl();
            case RETURN:
                return returnStatement();
            case SNAPSHOT:
                return snapshotStatement();
            case CREATE:
                return createStatement();
            case PERSIST:
                return persistStatement();
            case DESTROY:
                return destroyStatement();
            case UNDO:
                return undoStatement();
            case SWAP:
                return swapStatement();
            case WATCH:
                return watchStatement();
            case IDENTIFIER:
                return identifierStatement();
            default:
                throw error(peek(), "Expected a declaration, assignment, or statement.");
        }
    }

    // ---------- Declarations ----------

    // <type> -> int | float | bool | string | cache
    private Token type() {
        if (checkType()) {
            return advance();
        }
        throw error(peek(), "Expected a type (int, float, bool, string or cache).");
    }

    // <variableDeclaration> -> <type> IDENTIFIER <variableRest>
    private VarDeclaration variableDeclaration() {
        Token type = type();
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");
        return variableRest(type, name);
    }

    // <variableRest> -> <limit> <initializer> ;
    private VarDeclaration variableRest(Token type, Token name) {
        Expr[] bounds = limit();
        Expr initializer = initializer();
        consume(TokenType.SEMICOLON, "Expected ';' after variable declaration.");
        return new VarDeclaration(type, name, bounds == null ? null : bounds[0],
            bounds == null ? null : bounds[1], initializer);
    }

    // <limit> -> limit ( <expression> , <expression> ) | (empty)
    private Expr[] limit() {
        if (!match(TokenType.LIMIT)) {
            return null;
        }
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'limit'.");
        Expr min = expression();
        consume(TokenType.COMMA, "Expected ',' between limit bounds.");
        Expr max = expression();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after limit bounds.");
        return new Expr[] {min, max};
    }

    // <initializer> -> = <expression> | (empty)
    private Expr initializer() {
        return match(TokenType.ASSIGN) ? expression() : null;
    }

    // <functionDeclaration> -> func <functionHeader>
    private FunctionDecl functionDeclaration() {
        consume(TokenType.FUNC, "Expected 'func'.");
        return functionHeader();
    }

    // <functionHeader> -> main <functionRest> | <returnType> <functionName> <functionRest>
    private FunctionDecl functionHeader() {
        if (check(TokenType.MAIN)) {
            return functionRest(null, advance());
        }
        Token returnType = returnType();
        Token name = functionName();
        return functionRest(returnType, name);
    }

    // <returnType> -> void | <type>
    private Token returnType() {
        if (check(TokenType.VOID)) {
            return advance();
        }
        if (checkType()) {
            return type();
        }
        throw error(peek(), "Expected return type after 'func'.");
    }

    // <functionName> -> IDENTIFIER | main
    private Token functionName() {
        if (check(TokenType.IDENTIFIER) || check(TokenType.MAIN)) {
            return advance();
        }
        throw error(peek(), "Expected function name or 'main'.");
    }

    // <functionRest> -> ( <parameterList> ) <block>
    // Parameters and body, shared by 'func ...' declarations and C-style 'int main()'
    private FunctionDecl functionRest(Token returnType, Token name) {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after function name.");
        List<Parameter> parameters = parameterList();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after parameters.");

        if (name.type == TokenType.MAIN && currentFunctionName == null && !insideClass && mainHeader == null) {
            mainHeader = name;
        }

        // Remember which function we are in so 'return' can be checked against it
        Token outerName = currentFunctionName;
        Token outerType = currentReturnType;
        currentFunctionName = name;
        currentReturnType = returnType;
        List<Stmt> body;
        try {
            body = block();
        } finally {
            currentFunctionName = outerName;
            currentReturnType = outerType;
        }

        return new FunctionDecl(returnType, name, parameters, body);
    }

    // <parameterList> -> <parameter> <moreParameters> | (empty)
    private List<Parameter> parameterList() {
        List<Parameter> parameters = new ArrayList<>();
        if (check(TokenType.RIGHT_PARENTHESIS)) {
            return parameters;
        }
        parameters.add(parameter());
        moreParameters(parameters);
        return parameters;
    }

    // <moreParameters> -> , <parameter> <moreParameters> | (empty)
    // (the tail recursion is written as a loop)
    private void moreParameters(List<Parameter> parameters) {
        while (match(TokenType.COMMA)) {
            parameters.add(parameter());
        }
    }

    // <parameter> -> <type> IDENTIFIER
    private Parameter parameter() {
        if (!checkType()) {
            throw error(peek(), "Expected parameter type.");
        }
        Token type = type();
        Token name = consume(TokenType.IDENTIFIER, "Expected parameter name.");
        return new Parameter(type, name);
    }

    // <classDeclaration> -> class IDENTIFIER { <classBody> }
    private Stmt classDeclaration() {
        consume(TokenType.CLASS, "Expected 'class'.");
        Token name = consume(TokenType.IDENTIFIER, "Expected class name after 'class'.");
        consume(TokenType.LEFT_BRACE, "Expected '{' before class body.");

        List<VarDeclaration> fields = new ArrayList<>();
        List<FunctionDecl> methods = new ArrayList<>();

        boolean outerInsideClass = insideClass;
        insideClass = true;
        try {
            classBody(fields, methods);
        } finally {
            insideClass = outerInsideClass;
        }

        consume(TokenType.RIGHT_BRACE, "Expected '}' after class body.");
        return new ClassDecl(name, fields, methods);
    }

    // <classBody> -> <variableDeclaration> <classBody> | <functionDeclaration> <classBody> | (empty)
    private void classBody(List<VarDeclaration> fields, List<FunctionDecl> methods) {
        while (!check(TokenType.RIGHT_BRACE) && !isAtEnd()) {
            if (checkType()) {
                fields.add(variableDeclaration());
            } else if (check(TokenType.FUNC)) {
                methods.add(functionDeclaration());
            } else {
                throw error(peek(), "Expected field declaration or 'func' method inside class body.");
            }
        }
    }

    // ---------- Blocks ----------

    // <block> -> { <statementList> }
    private List<Stmt> block() {
        Token open = consume(TokenType.LEFT_BRACE, "Expected '{' to start block.");
        List<Stmt> statements = statementList();

        if (isAtEnd()) {
            throw error(peek(), "Expected '}' to close the block opened on line " + open.line + ".");
        }
        consume(TokenType.RIGHT_BRACE, "Expected '}' after block.");
        return statements;
    }

    // <statementList> -> <statement> <statementList> | (empty)     (empty when the next token is '}')
    private List<Stmt> statementList() {
        List<Stmt> statements = new ArrayList<>();
        while (!check(TokenType.RIGHT_BRACE) && !isAtEnd() && errors.size() < MAX_ERRORS) {
            int start = current;
            try {
                statements.add(statement());
            } catch (ClampzError e) {
                // Record the error, skip to the next statement, and keep parsing this block
                report(withKeywordHint(e, start));
                synchronize(start, false);
            }
        }
        return statements;
    }

    // ---------- Input and output ----------

    // <printStatement> -> print ( <expression> ) ;
    private Stmt printStatement() {
        consume(TokenType.PRINT, "Expected 'print'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after print.");
        Expr value = expression();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after print value.");
        consume(TokenType.SEMICOLON, "Expected ';' after print statement.");
        return new PrintStatement(value);
    }

    // <readStatement> -> read <readTarget> ;
    private Stmt readStatement() {
        consume(TokenType.READ, "Expected 'read'.");
        Token name = readTarget();
        consume(TokenType.SEMICOLON, "Expected ';' after 'read' statement.");
        return new ReadStatement(name);
    }

    // <readTarget> -> ( IDENTIFIER ) | IDENTIFIER
    private Token readTarget() {
        if (match(TokenType.LEFT_PARENTHESIS)) {
            Token name = consume(TokenType.IDENTIFIER, "Expected variable name in 'read' statement.");
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after variable name.");
            return name;
        }
        return consume(TokenType.IDENTIFIER, "Expected variable name in 'read' statement.");
    }

    // ---------- Condition ----------

    // <conditionalStatement> -> on ( <expression> ) <block> <elseBranches>
    private Stmt conditionalStatement() {
        consume(TokenType.ON, "Expected 'on'.");
        if (!check(TokenType.LEFT_PARENTHESIS)) {
            throw error(peek(), "The first 'on' branch requires a condition.");
        }
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' before condition.");
        Expr condition = expression();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after condition.");

        List<Branch> branches = new ArrayList<>();
        branches.add(new Branch(condition, block()));
        elseBranches(branches);
        return new Conditional(branches);
    }

    // <elseBranches> -> on <elseBranch> | (empty)
    // An 'on' right after a branch always continues the same statement (like the dangling else).
    private void elseBranches(List<Branch> branches) {
        if (match(TokenType.ON)) {
            elseBranch(branches);
        }
    }

    // <elseBranch> -> ( <expression> ) <block> <elseBranches> | <block>
    // With a condition it is an else-if; without one it is the else, which must come last.
    private void elseBranch(List<Branch> branches) {
        if (match(TokenType.LEFT_PARENTHESIS)) {
            Expr condition = expression();
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after condition.");
            branches.add(new Branch(condition, block()));
            elseBranches(branches);
            return;
        }
        branches.add(new Branch(null, block()));
        if (check(TokenType.ON)) {
            throw error(peek(), "An else branch must be the final branch.");
        }
    }

    // ---------- Iteration ----------

    // <forStatement> -> for ( <forInit> <forCondition> ; <forUpdate> ) <block>
    private Stmt forStatement() {
        consume(TokenType.FOR, "Expected 'for'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after for.");
        Stmt initializer = forInit();
        Expr condition = forCondition();
        consume(TokenType.SEMICOLON, "Expected ';' after loop condition.");
        Stmt update = forUpdate();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after for clauses.");

        List<Stmt> body = block();
        return new ForLoop(initializer, condition, update, body);
    }

    // <forInit> -> <variableDeclaration> | IDENTIFIER <assignmentRest> | ;
    private Stmt forInit() {
        if (match(TokenType.SEMICOLON)) {
            return null;
        }
        if (checkType()) {
            return variableDeclaration();
        }
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");
        return assignmentRest(name);
    }

    // <forCondition> -> <expression> | (empty)
    private Expr forCondition() {
        return check(TokenType.SEMICOLON) ? null : expression();
    }

    // <forUpdate> -> IDENTIFIER <updateRest> | (empty)
    private Stmt forUpdate() {
        if (check(TokenType.RIGHT_PARENTHESIS)) {
            return null;
        }
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable in loop update.");
        return updateRest(name);
    }

    // <updateRest> -> ++ | -- | = <expression>
    private Stmt updateRest(Token name) {
        if (match(TokenType.INCREMENT)) {
            return new Increment(name, 1);
        }
        if (match(TokenType.DECREMENT)) {
            return new Increment(name, -1);
        }
        if (match(TokenType.ASSIGN)) {
            return new Assignment(name, expression());
        }
        throw error(peek(), "Expected ++, --, or = in loop update.");
    }

    // <loopControl> -> stop ; | skip ;
    private Stmt loopControl() {
        Token keyword = advance();
        consume(TokenType.SEMICOLON, "Expected ';' after " + keyword.lexeme + ".");
        return new LoopControl(keyword, keyword.type == TokenType.STOP);
    }

    // <returnStatement> -> return <returnValue> ;   -- checked against the enclosing function's return type
    private Stmt returnStatement() {
        Token keyword = consume(TokenType.RETURN, "Expected 'return'.");
        Expr value = returnValue();
        consume(TokenType.SEMICOLON, "Expected ';' after return statement.");

        // The statement itself is well-formed, so these are reported without stopping the parse
        if (currentFunctionName == null) {
            report(errorAt(keyword, "'return' can only be used inside a function."));
        } else {
            String function = "'" + currentFunctionName.lexeme + "'";
            if (currentReturnType != null && currentReturnType.type == TokenType.VOID && value != null) {
                report(errorAt(keyword, "Function " + function + " is void, so it cannot return a value."));
            }
            if (currentReturnType != null && currentReturnType.type != TokenType.VOID && value == null) {
                String type = currentReturnType.lexeme;
                String article = "aeiou".indexOf(type.charAt(0)) >= 0 ? "an " : "a ";
                report(errorAt(keyword, "Function " + function + " must return " + article + type + " value."));
            }
        }
        return new ReturnStatement(keyword, value);
    }

    // <returnValue> -> <expression> | (empty)
    private Expr returnValue() {
        return check(TokenType.SEMICOLON) ? null : expression();
    }

    // ---------- CLAMPZ statements ----------

    // <snapshotStatement> -> snapshot ( IDENTIFIER , STRING_LITERAL ) ;
    private Stmt snapshotStatement() {
        consume(TokenType.SNAPSHOT, "Expected 'snapshot'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'snapshot'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or object name in 'snapshot'.");
        consume(TokenType.COMMA, "Expected ',' after target variable.");
        Token label = consume(TokenType.STRING_LITERAL, "Expected string label in 'snapshot'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after snapshot label.");
        consume(TokenType.SEMICOLON, "Expected ';' after snapshot statement.");
        return new SnapshotStatement(target, label);
    }

    // <createStatement> -> create ( IDENTIFIER , IDENTIFIER ) ;
    private Stmt createStatement() {
        consume(TokenType.CREATE, "Expected 'create'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'create'.");
        Token className = consume(TokenType.IDENTIFIER, "Expected class name in 'create'.");
        consume(TokenType.COMMA, "Expected ',' between class name and instance name.");
        Token instanceName = consume(TokenType.IDENTIFIER, "Expected instance name in 'create'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after 'create' arguments.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'create' statement.");
        return new CreateStatement(className, instanceName);
    }

    // <persistStatement> -> persist ( IDENTIFIER ) ;
    private Stmt persistStatement() {
        consume(TokenType.PERSIST, "Expected 'persist'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'persist'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or instance name in 'persist'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after persisted target.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'persist' statement.");
        return new PersistStatement(target);
    }

    // <destroyStatement> -> destroy ( <destroyTarget> ) ;
    private Stmt destroyStatement() {
        consume(TokenType.DESTROY, "Expected 'destroy'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'destroy'.");
        Token target = destroyTarget();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after 'destroy' arguments.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'destroy' statement.");
        return new DestroyStatement(target);
    }

    // <destroyTarget> -> IDENTIFIER | (empty)      (empty destroys everything)
    private Token destroyTarget() {
        if (check(TokenType.RIGHT_PARENTHESIS)) {
            return null;
        }
        return consume(TokenType.IDENTIFIER, "Expected instance or class name in 'destroy'.");
    }

    // <undoStatement> -> undo ( IDENTIFIER ) ;
    private Stmt undoStatement() {
        consume(TokenType.UNDO, "Expected 'undo'.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'undo'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or object name in 'undo'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after undo target.");
        consume(TokenType.SEMICOLON, "Expected ';' after undo statement.");
        return new UndoStatement(target);
    }

    // <swapStatement> -> swap <swapPair> ;
    private Stmt swapStatement() {
        consume(TokenType.SWAP, "Expected 'swap'.");
        Token[] pair = swapPair();
        consume(TokenType.SEMICOLON, "Expected ';' after swap statement.");
        return new SwapStatement(pair[0], pair[1]);
    }

    // <swapPair> -> ( IDENTIFIER , IDENTIFIER ) | IDENTIFIER , IDENTIFIER
    private Token[] swapPair() {
        boolean hasParen = match(TokenType.LEFT_PARENTHESIS);
        Token first = consume(TokenType.IDENTIFIER, "Expected first variable name in 'swap'.");
        consume(TokenType.COMMA, "Expected ',' between variables in 'swap'.");
        Token second = consume(TokenType.IDENTIFIER, "Expected second variable name in 'swap'.");
        if (hasParen) {
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after swap variables.");
        }
        return new Token[] {first, second};
    }

    // <watchStatement> -> watch <watchTarget> <block>
    private Stmt watchStatement() {
        consume(TokenType.WATCH, "Expected 'watch'.");
        Token target = watchTarget();
        List<Stmt> body = block();
        return new WatchStatement(target, body);
    }

    // <watchTarget> -> ( IDENTIFIER ) | IDENTIFIER
    private Token watchTarget() {
        if (match(TokenType.LEFT_PARENTHESIS)) {
            Token target = consume(TokenType.IDENTIFIER, "Expected variable name to watch.");
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after watched variable.");
            return target;
        }
        return consume(TokenType.IDENTIFIER, "Expected variable name to watch.");
    }

    // ---------- Assignment, calls and member access (all start with a name) ----------

    // <identifierStatement> -> IDENTIFIER <identifierRest>
    private Stmt identifierStatement() {
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");
        return identifierRest(name);
    }

    // <identifierRest> -> <assignmentRest> | ( <arguments> ) ; | . IDENTIFIER <memberRest>
    private Stmt identifierRest(Token name) {
        if (match(TokenType.LEFT_PARENTHESIS)) {
            List<Expr> arguments = arguments();
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after arguments.");
            consume(TokenType.SEMICOLON, "Expected ';' after function call.");
            return new CallStatement(new CallExpr(name, arguments));
        }
        if (match(TokenType.DOT)) {
            Token member = consume(TokenType.IDENTIFIER, "Expected field or method name after '.'.");
            return memberRest(new Variable(name), member);
        }
        return assignmentRest(name);
    }

    // <assignmentRest> -> = <expression> ; | ++ ; | -- ;
    private Stmt assignmentRest(Token name) {
        if (match(TokenType.INCREMENT)) {
            consume(TokenType.SEMICOLON, "Expected ';' after increment.");
            return new Increment(name, 1);
        }
        if (match(TokenType.DECREMENT)) {
            consume(TokenType.SEMICOLON, "Expected ';' after decrement.");
            return new Increment(name, -1);
        }
        consume(TokenType.ASSIGN, "Expected '=' after variable name.");
        Expr value = expression();
        consume(TokenType.SEMICOLON, "Expected ';' after assignment.");
        return new Assignment(name, value);
    }

    // <memberRest> -> . IDENTIFIER <memberRest> | ( <arguments> ) <methodCallRest> | = <expression> ;
    // 'object' is everything before the member just read: obj.a.b = 1;  obj.move(2);
    private Stmt memberRest(Expr object, Token member) {
        if (match(TokenType.DOT)) {
            Token next = consume(TokenType.IDENTIFIER, "Expected field or method name after '.'.");
            return memberRest(new GetExpr(object, member), next);
        }
        if (match(TokenType.LEFT_PARENTHESIS)) {
            List<Expr> arguments = arguments();
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after arguments.");
            return methodCallRest(new MethodCallExpr(object, member, arguments));
        }
        consume(TokenType.ASSIGN, "Expected '=' after object field.");
        Expr value = expression();
        consume(TokenType.SEMICOLON, "Expected ';' after field assignment.");
        return new FieldAssignment(object, member, value);
    }

    // <methodCallRest> -> ; | . IDENTIFIER <memberRest>
    private Stmt methodCallRest(MethodCallExpr call) {
        if (match(TokenType.DOT)) {
            Token next = consume(TokenType.IDENTIFIER, "Expected field or method name after '.'.");
            return memberRest(call, next);
        }
        consume(TokenType.SEMICOLON, "Expected ';' after method call.");
        return new MethodCallStatement(call);
    }

    // =========================================================================
    // 4. EXPRESSION PARSERS (PRECEDENCE LADDER: LOWEST -> HIGHEST)
    // =========================================================================

    private Expr expression() {
        return logicalOr();
    }

    private Expr logicalOr() {
        Expr expr = logicalAnd();

        while (match(TokenType.OR)) {
            Token operator = previous();
            Expr right = logicalAnd();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr logicalAnd() {
        Expr expr = equality();

        while (match(TokenType.AND)) {
            Token operator = previous();
            Expr right = equality();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr equality() {
        Expr expr = comparison();

        while (match(TokenType.EQUAL, TokenType.NOT_EQUAL)) {
            Token operator = previous();
            Expr right = comparison();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr comparison() {
        Expr expr = term();

        while (match(TokenType.GREATER_THAN, TokenType.GREATER_EQUAL, TokenType.LESS_THAN, TokenType.LESS_EQUAL)) {
            Token operator = previous();
            Expr right = term();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr term() {
        Expr expr = factor();

        while (match(TokenType.PLUS, TokenType.MINUS)) {
            Token operator = previous();
            Expr right = factor();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr factor() {
        Expr expr = power();

        while (match(TokenType.MULTIPLY, TokenType.DIVIDE, TokenType.MODULO)) {
            Token operator = previous();
            Expr right = power();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr power() {
        Expr expr = unary();

        while (match(TokenType.POWER)) {
            Token operator = previous();
            Expr right = unary();
            expr = new Binary(expr, operator, right);
        }

        return expr;
    }

    private Expr unary() {
        if (match(TokenType.NOT, TokenType.MINUS)) {
            Token operator = previous();
            Expr right = unary();
            return new Unary(operator, right);
        }

        return primary();
    }

    // <primary> -> BOOL_LITERAL | INTEGER | FLOAT_LITERAL | STRING_LITERAL | ( <expression> )
    //            | IDENTIFIER <callSuffix> <memberAccess>
    private Expr primary() {
        if (match(TokenType.BOOL_LITERAL,
                TokenType.INTEGER, TokenType.FLOAT_LITERAL, TokenType.STRING_LITERAL)) {
            return new Literal(previous());
        }

        if (match(TokenType.LEFT_PARENTHESIS)) {
            Expr expr = expression();
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after expression.");
            return new Grouping(expr);
        }

        if (match(TokenType.IDENTIFIER)) {
            return memberAccess(callSuffix(previous()));
        }

        throw error(peek(), "Expected an expression.");
    }

    // <callSuffix> -> ( <arguments> ) | (empty)
    // name(...) is a call; a name on its own is a variable
    private Expr callSuffix(Token name) {
        if (!match(TokenType.LEFT_PARENTHESIS)) {
            return new Variable(name);
        }
        List<Expr> arguments = arguments();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after arguments.");
        return new CallExpr(name, arguments);
    }

    // <memberAccess> -> . IDENTIFIER <callSuffix> <memberAccess> | (empty)
    // obj.field, obj.method(...), and chains of them
    private Expr memberAccess(Expr object) {
        if (!match(TokenType.DOT)) {
            return object;
        }
        Token member = consume(TokenType.IDENTIFIER, "Expected field or method name after '.'.");
        Expr suffix = callSuffix(member);
        Expr expr = suffix instanceof CallExpr call
            ? new MethodCallExpr(object, member, call.arguments)
            : new GetExpr(object, member);
        return memberAccess(expr);
    }

    // <arguments> -> <expression> <moreArguments> | (empty)      (empty when the next token is ')')
    private List<Expr> arguments() {
        List<Expr> arguments = new ArrayList<>();
        if (check(TokenType.RIGHT_PARENTHESIS)) {
            return arguments;
        }
        arguments.add(expression());
        moreArguments(arguments);
        return arguments;
    }

    // <moreArguments> -> , <expression> <moreArguments> | (empty)
    // (the tail recursion is written as a loop)
    private void moreArguments(List<Expr> arguments) {
        while (match(TokenType.COMMA)) {
            arguments.add(expression());
        }
    }

    // =========================================================================
    // 5. READING TOKENS & ERROR HELPERS
    // =========================================================================

    private boolean match(TokenType... types) {
        for (TokenType type : types) {
            if (check(type)) {
                advance();
                return true;
            }
        }
        return false;
    }

    private Token consume(TokenType type, String message) {
        if (check(type)) {
            return advance();
        }
        // A ';' forgotten at the end of a line: report it, then carry on as if it were there,
        // so the next line is still checked instead of being skipped by error recovery
        if (type == TokenType.SEMICOLON && current > 0 && peek().line > previous().line) {
            report(errorAfter(previous(), message));
            return previous();
        }
        // A missing ';' or ')' belongs at the end of what came before it, not on the next line
        if ((type == TokenType.SEMICOLON || type == TokenType.RIGHT_PARENTHESIS) && current > 0) {
            throw errorAfter(previous(), message);
        }
        throw error(peek(), message);
    }

    private boolean check(TokenType type) {
        if (isAtEnd())
            return false;
        return peek().type == type;
    }

    // Is the next token one of the variable types?
    private boolean checkType() {
        return check(TokenType.INT) || check(TokenType.FLOAT) || check(TokenType.BOOL)
            || check(TokenType.STRING) || check(TokenType.CACHE);
    }

    // Move past the current token (the parser has matched it)
    private Token advance() {
        if (!isAtEnd()) {
            if (trace != null) {
                recordStep(current);
            }
            current++;
        }
        return previous();
    }

    private boolean isAtEnd() {
        return peek().type == TokenType.EOF;
    }

    // The lookahead token: the parser only ever looks one token ahead
    private Token peek() {
        return at(current);
    }

    private Token previous() {
        return tokens.get(current - 1);
    }

    // Token number i of the input. Rows are read from the symbol table one at a time,
    // the first time the parser needs them.
    private Token at(int i) {
        while (tokens.size() <= i) {
            if (!tokens.isEmpty() && tokens.get(tokens.size() - 1).type == TokenType.EOF) {
                return tokens.get(tokens.size() - 1);
            }
            tokens.add(input.nextToken());
            rows.add(input.row());
        }
        return tokens.get(i);
    }

    // Error pointing at a token: says what was expected and what was actually there
    private ClampzError error(Token token, String message) {
        return new ClampzError(ClampzError.Stage.PARSE, token.line, token.column,
            message + " Found " + describe(token) + ".");
    }

    // Error about a token that is itself fine but not allowed where it is
    private ClampzError errorAt(Token token, String message) {
        return new ClampzError(ClampzError.Stage.PARSE, token.line, token.column, message);
    }

    // Error pointing just past a token, for things missing at the end of a line
    private ClampzError errorAfter(Token token, String message) {
        Token next = peek();
        String found = next.line == token.line ? describe(next)
            : describe(next) + (next.type == TokenType.EOF ? "" : " on line " + next.line);
        return new ClampzError(ClampzError.Stage.PARSE, token.line, token.column + token.lexeme.length(),
            message + " Found " + found + " instead.");
    }

    private static String describe(Token token) {
        return token.type == TokenType.EOF ? "the end of the file" : "'" + token.lexeme + "'";
    }

    // Records an error, keeping only one per source position so knock-on errors don't pile up
    private void report(ClampzError error) {
        if (errors.size() >= MAX_ERRORS) {
            return;
        }
        for (ClampzError existing : errors) {
            if (existing.line == error.line && existing.column == error.column) {
                return;
            }
        }
        errors.add(error);
    }

    // ---------- Parse trace ----------

    // Methods that read tokens but are not grammar rules
    private static final Set<String> HELPERS = Set.of(
        "advance", "match", "consume", "check", "checkType", "peek", "previous", "at", "isAtEnd", "recordStep");

    // Note which rule matched token number 'index': the innermost grammar-rule method on the call
    // stack. The number of rule methods on the stack is how deep the recursive descent is.
    private void recordStep(int index) {
        if (trace.size() >= MAX_TRACE) {
            traceTruncated = true;
            return;
        }
        List<String> active = StackWalker.getInstance().walk(frames -> frames
            .filter(f -> f.getClassName().equals(Parser.class.getName()))
            .map(StackWalker.StackFrame::getMethodName)
            .filter(name -> !HELPERS.contains(name) && !name.startsWith("lambda$"))
            .toList());
        String method = active.isEmpty() ? "parse" : active.get(0);
        String rule = switch (method) {
            case "parse" -> "program";
            case "synchronize" -> "error recovery: skipped";
            default -> method;
        };
        trace.add(new TraceStep(trace.size() + 1, rows.get(index), tokens.get(index), rule,
            Math.max(0, active.size() - 1)));
    }

    // ---------- Error recovery (panic mode) ----------

    // Skip tokens until a point where parsing can safely resume: just after a ';',
    // after a complete { } block, before a '}' that closes the enclosing block,
    // or before a keyword that starts a new statement (or declaration, at top level).
    private void synchronize(int start, boolean topLevel) {
        int depth = 0;
        // Open '(' on the current line, so the ';'s inside 'for (...; ...; ...)' don't end the skip.
        // Reset on each new line, so an unclosed '(' can't swallow the statements after it.
        int parens = 0;
        int parenLine = peek().line;
        while (!isAtEnd()) {
            if (peek().line != parenLine) {
                parens = 0;
                parenLine = peek().line;
            }
            // Always move past the token that started the failed statement, so the parser makes progress
            if (depth == 0 && parens == 0 && current > start) {
                if (!topLevel && check(TokenType.RIGHT_BRACE)) {
                    return;
                }
                if (startsStatement(peek().type, topLevel)) {
                    return;
                }
            }
            // At top level a type word can sit inside a broken declaration ('fucn int f() {...}'),
            // so there only a ';', a finished block, 'func' or 'class' end the skip (see startsStatement)

            Token token = advance();
            if (token.type == TokenType.LEFT_PARENTHESIS) {
                parens++;
            } else if (token.type == TokenType.RIGHT_PARENTHESIS && parens > 0) {
                parens--;
            } else if (token.type == TokenType.LEFT_BRACE) {
                parens = 0;
                depth++;
            } else if (token.type == TokenType.RIGHT_BRACE && depth > 0) {
                depth--;
                // A finished block ends the broken statement, unless an 'on' chain continues
                if (depth == 0 && !check(TokenType.ON)) {
                    return;
                }
            } else if (token.type == TokenType.SEMICOLON && depth == 0 && parens == 0) {
                return;
            }
        }
    }

    private static boolean startsStatement(TokenType type, boolean topLevel) {
        switch (type) {
            case FUNC: case CLASS:
                return true;
            case INT: case FLOAT: case BOOL: case STRING: case CACHE: case VOID:
                return !topLevel;
            case PRINT: case READ: case ON: case FOR: case STOP: case SKIP: case RETURN: case SNAPSHOT:
            case CREATE: case PERSIST: case DESTROY: case UNDO: case SWAP: case WATCH:
                return !topLevel;
            default:
                return false;
        }
    }

    // ---------- "Did you mean ...?" hints for misspelled keywords ----------

    private static final String[] KEYWORDS = {
        "int", "float", "bool", "string", "void", "cache", "class", "func", "main", "return",
        "print", "read", "for", "on", "stop", "skip", "snapshot", "undo", "destroy", "create",
        "watch", "persist", "swap", "limit", "true", "false"
    };

    // If the failed statement began with an unknown word that is close to a keyword
    // (e.g. 'pirnt', 'fucn', 'retrun'), add a suggestion to the error message
    private ClampzError withKeywordHint(ClampzError error, int start) {
        Token first = tokens.get(start);
        if (first.type != TokenType.IDENTIFIER || first.lexeme.length() < 3) {
            return error;
        }
        String best = null;
        int bestDistance = 3;
        for (String keyword : KEYWORDS) {
            int distance = editDistance(first.lexeme.toLowerCase(), keyword);
            if (distance < bestDistance && distance < keyword.length() / 2 + 1) {
                best = keyword;
                bestDistance = distance;
            }
        }
        return best == null ? error
            : error.withHint("Did you mean '" + best + "' instead of '" + first.lexeme + "'?");
    }

    // Levenshtein distance, counting a swap of two neighbouring letters as one edit
    private static int editDistance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

}
