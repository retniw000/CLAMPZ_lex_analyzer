package parser;

import diagnostics.ClampzError;
import lexer.Token;
import lexer.TokenType;

import java.util.ArrayList;
import java.util.List;

public class Parser {

    // =========================================================================
    // 1. FIELDS & ENTRY POINT
    // =========================================================================

    // Stop collecting after this many errors; later ones are usually knock-on effects
    private static final int MAX_ERRORS = 25;

    private final List<Token> tokens;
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

    public Parser(List<Token> tokens) {
        this.tokens = tokens;
    }

    public List<ClampzError> getErrors() {
        return errors;
    }

    // Parse the entire program. Like C, a program needs exactly one main function,
    // and only declarations (variables, classes, functions) may appear outside it.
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

    // Anything allowed outside main: a C-style main, a global variable, a class, or a function
    private Stmt topLevelDeclaration() {
        // int main() { ... }  /  void main() { ... }  (same as func int main() / func void main())
        if (checkMainReturnType() && checkNext(TokenType.MAIN)) {
            Token returnType = advance();
            Token name = advance();
            return finishFunction(returnType, name);
        }

        if (check(TokenType.FUNC) || check(TokenType.CLASS) || check(TokenType.INT) || check(TokenType.FLOAT)
                || check(TokenType.BOOL) || check(TokenType.STRING) || check(TokenType.CACHE)) {
            return statement();
        }

        throw error(peek(), "Only declarations (variables, classes and functions) are allowed outside main. "
            + "Move this statement inside main().");
    }

    private boolean checkMainReturnType() {
        return check(TokenType.INT) || check(TokenType.VOID) || check(TokenType.FLOAT)
            || check(TokenType.BOOL) || check(TokenType.STRING);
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
    // 3. STATEMENT PARSERS
    // =========================================================================

    private Stmt statement() {
        if (matchType()) {
            return variableDeclaration(previous());
        }

        if (match(TokenType.FUNC)) {
            return functionDeclaration();
        }

        if (match(TokenType.PRINT)) {
            return printStatement();
        }

        if (match(TokenType.READ)) {
            return readStatement();
        }

        if (match(TokenType.ON)) {
            return conditionalStatement();
        }

        if (match(TokenType.FOR)) {
            return forStatement();
        }

        if (match(TokenType.STOP)) {
            Token keyword = previous();
            consume(TokenType.SEMICOLON, "Expected ';' after stop.");
            return new LoopControl(keyword, true);
        }

        if (match(TokenType.SKIP)) {
            Token keyword = previous();
            consume(TokenType.SEMICOLON, "Expected ';' after skip.");
            return new LoopControl(keyword, false);
        }

        if (match(TokenType.RETURN)) {
            return returnStatement();
        }

        if (KeywordNoise(TokenType.SNAPSHOT, "snap", "shot")) {
            return snapshotStatement();
        }

        if (match(TokenType.CLASS)) {
            return classDeclaration();
        }

        if (match(TokenType.CREATE)) {
            return createStatement();
        }

        if (match(TokenType.PERSIST)) {
            return persistStatement();
        }

        if (match(TokenType.DESTROY)) {
            return destroyStatement();
        }

        if (match(TokenType.UNDO)) {
            return undoStatement();
        }

        if (match(TokenType.SWAP)) {
            return swapStatement();
        }

        if (match(TokenType.WATCH)) {
            return watchStatement();
        }

        if (check(TokenType.IDENTIFIER)) {
            if (checkNext(TokenType.DOT)) {
                return memberStatement();
            }
            if (checkNext(TokenType.LEFT_PARENTHESIS)) {
                return callStatement();
            }
            return assignment();
        }

        throw error(peek(), "Expected a declaration, assignment, or statement.");
    }

    private Stmt variableDeclaration(Token type) {
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");

        Expr minLimit = null;
        Expr maxLimit = null;

        if (KeywordNoise(TokenType.LIMIT, "lim", "it")) {
            consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'limit'.");
            minLimit = expression();
            consume(TokenType.COMMA, "Expected ',' between limit bounds.");
            maxLimit = expression();
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after limit bounds.");
        }

        Expr initializer = null;
        if (match(TokenType.ASSIGN)) {
            initializer = expression();
        }

        consume(TokenType.SEMICOLON, "Expected ';' after variable declaration.");
        return new VarDeclaration(type, name, minLimit, maxLimit, initializer);
    }

    private Stmt assignment() {
        return assignmentStatement(true);
    }

    private Stmt assignmentStatement(boolean consumeSemicolon) {
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable name.");

        if (match(TokenType.INCREMENT)) {
            if (consumeSemicolon) {
                consume(TokenType.SEMICOLON, "Expected ';' after increment.");
            }
            return new Increment(name, 1);
        }

        if (match(TokenType.DECREMENT)) {
            if (consumeSemicolon) {
                consume(TokenType.SEMICOLON, "Expected ';' after decrement.");
            }
            return new Increment(name, -1);
        }

        consume(TokenType.ASSIGN, "Expected '=' after variable name.");
        Expr value = expression();

        if (consumeSemicolon) {
            consume(TokenType.SEMICOLON, "Expected ';' after assignment.");
        }

        return new Assignment(name, value);
    }

    // return [expression] ;  -- checked against the enclosing function's return type
    private Stmt returnStatement() {
        Token keyword = previous();
        Expr value = null;
        if (!check(TokenType.SEMICOLON)) {
            value = expression();
        }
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

    private Stmt printStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after print.");
        Expr value = expression();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after print value.");
        consume(TokenType.SEMICOLON, "Expected ';' after print statement.");
        return new PrintStatement(value);
    }

    private Stmt readStatement() {
        boolean hasParen = match(TokenType.LEFT_PARENTHESIS);
        Token name = consume(TokenType.IDENTIFIER, "Expected variable name in 'read' statement.");
        if (hasParen) {
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after variable name.");
        }
        consume(TokenType.SEMICOLON, "Expected ';' after 'read' statement.");
        return new ReadStatement(name);
    }

    private Stmt snapshotStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'snapshot'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or object name in 'snapshot'.");
        consume(TokenType.COMMA, "Expected ',' after target variable.");
        Token label = consume(TokenType.STRING_LITERAL, "Expected string label in 'snapshot'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after snapshot label.");
        consume(TokenType.SEMICOLON, "Expected ';' after snapshot statement.");
        return new SnapshotStatement(target, label);
    }

    private Stmt undoStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'undo'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or object name in 'undo'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after undo target.");
        consume(TokenType.SEMICOLON, "Expected ';' after undo statement.");
        return new UndoStatement(target);
    }

    private Stmt swapStatement() {
        boolean hasParen = match(TokenType.LEFT_PARENTHESIS);
        Token first = consume(TokenType.IDENTIFIER, "Expected first variable name in 'swap'.");
        consume(TokenType.COMMA, "Expected ',' between variables in 'swap'.");
        Token second = consume(TokenType.IDENTIFIER, "Expected second variable name in 'swap'.");
        if (hasParen) {
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after swap variables.");
        }
        consume(TokenType.SEMICOLON, "Expected ';' after swap statement.");
        return new SwapStatement(first, second);
    }

    private Stmt watchStatement() {
        boolean hasParen = match(TokenType.LEFT_PARENTHESIS);
        Token target = consume(TokenType.IDENTIFIER, "Expected variable name to watch.");
        if (hasParen) {
            consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after watched variable.");
        }
        List<Stmt> body = block();
        return new WatchStatement(target, body);
    }

    private Stmt classDeclaration() {
        Token name = consume(TokenType.IDENTIFIER, "Expected class name after 'class'.");
        consume(TokenType.LEFT_BRACE, "Expected '{' before class body.");

        List<VarDeclaration> fields = new ArrayList<>();
        List<FunctionDecl> methods = new ArrayList<>();

        boolean outerInsideClass = insideClass;
        insideClass = true;
        try {
            while (!check(TokenType.RIGHT_BRACE) && !isAtEnd()) {
                if (matchType()) {
                    fields.add((VarDeclaration) variableDeclaration(previous()));
                } else if (match(TokenType.FUNC)) {
                    methods.add((FunctionDecl) functionDeclaration());
                } else {
                    throw error(peek(), "Expected field declaration or 'func' method inside class body.");
                }
            }
        } finally {
            insideClass = outerInsideClass;
        }

        consume(TokenType.RIGHT_BRACE, "Expected '}' after class body.");
        return new ClassDecl(name, fields, methods);
    }

    private Stmt createStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'create'.");
        Token className = consume(TokenType.IDENTIFIER, "Expected class name in 'create'.");
        consume(TokenType.COMMA, "Expected ',' between class name and instance name.");
        Token instanceName = consume(TokenType.IDENTIFIER, "Expected instance name in 'create'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after 'create' arguments.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'create' statement.");
        return new CreateStatement(className, instanceName);
    }

    private Stmt persistStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'persist'.");
        Token target = consume(TokenType.IDENTIFIER, "Expected variable or instance name in 'persist'.");
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after persisted target.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'persist' statement.");
        return new PersistStatement(target);
    }

    private Stmt destroyStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after 'destroy'.");
        Token target = null;
        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            target = consume(TokenType.IDENTIFIER, "Expected instance or class name in 'destroy'.");
        }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after 'destroy' arguments.");
        consume(TokenType.SEMICOLON, "Expected ';' after 'destroy' statement.");
        return new DestroyStatement(target);
    }

    private Stmt memberStatement() {
        Expr expr = primary();

        if (expr instanceof MethodCallExpr) {
            consume(TokenType.SEMICOLON, "Expected ';' after method call.");
            return new MethodCallStatement((MethodCallExpr) expr);
        }

        if (expr instanceof GetExpr) {
            GetExpr get = (GetExpr) expr;
            consume(TokenType.ASSIGN, "Expected '=' after object field.");
            Expr value = expression();
            consume(TokenType.SEMICOLON, "Expected ';' after field assignment.");
            return new FieldAssignment(get.object, get.name, value);
        }

        throw error(peek(), "Invalid member access statement.");
    }

    private Stmt functionDeclaration() {
        Token returnType = null;
        Token name;

        if (match(TokenType.MAIN)) {
            name = previous();
        } else {
            if (match(TokenType.VOID) || matchType()) {
                returnType = previous();
            } else {
                throw error(peek(), "Expected return type after 'func'.");
            }

            if (match(TokenType.IDENTIFIER, TokenType.MAIN)) {
                name = previous();
            } else {
                throw error(peek(), "Expected function name or 'main'.");
            }
        }

        return finishFunction(returnType, name);
    }

    // Parameters and body, shared by 'func ...' declarations and C-style 'int main()'
    private Stmt finishFunction(Token returnType, Token name) {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after function name.");
        List<Parameter> parameters = new ArrayList<>();

        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            do {
                if (!matchType()) {
                    throw error(peek(), "Expected parameter type.");
                }
                Token paramType = previous();
                Token paramName = consume(TokenType.IDENTIFIER, "Expected parameter name.");
                parameters.add(new Parameter(paramType, paramName));
            } while (match(TokenType.COMMA));
        }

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

    private Stmt callStatement() {
        Token callee = consume(TokenType.IDENTIFIER, "Expected function name.");
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after function name.");
        CallExpr call = finishCall(callee);
        consume(TokenType.SEMICOLON, "Expected ';' after function call.");
        return new CallStatement(call);
    }

    private Stmt conditionalStatement() {
        List<Branch> branches = new ArrayList<>();

        if (!check(TokenType.LEFT_PARENTHESIS)) {
            throw error(peek(), "The first 'on' branch requires a condition.");
        }

        Expr condition = parseCondition();
        List<Stmt> body = block();
        branches.add(new Branch(condition, body));

        while (match(TokenType.ON)) {
            Expr nextCondition = null;

            if (match(TokenType.LEFT_PARENTHESIS)) {
                if (branches.get(branches.size() - 1).condition == null) {
                    throw error(previous(), "Cannot add an else-if after an else branch.");
                }
                nextCondition = expression();
                consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after condition.");
            } else {
                if (branches.get(branches.size() - 1).condition == null) {
                    throw error(peek(), "Only one else branch is allowed.");
                }
            }

            List<Stmt> nextBody = block();
            branches.add(new Branch(nextCondition, nextBody));

            if (nextCondition == null && check(TokenType.ON)) {
                throw error(peek(), "An else branch must be the final branch.");
            }
        }

        return new Conditional(branches);
    }

    private Stmt forStatement() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' after for.");

        Stmt initializer = null;
        if (match(TokenType.SEMICOLON)) {
            initializer = null;
        } else if (match(TokenType.INT, TokenType.FLOAT, TokenType.BOOL, TokenType.STRING)) {
            initializer = variableDeclaration(previous());
        } else {
            initializer = assignmentStatement(true);
        }

        Expr condition = null;
        if (!check(TokenType.SEMICOLON)) {
            condition = expression();
        }
        consume(TokenType.SEMICOLON, "Expected ';' after loop condition.");

        Stmt increment = null;
        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            increment = forUpdate();
        }
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after for clauses.");

        List<Stmt> body = block();
        return new ForLoop(initializer, condition, increment, body);
    }

    private Stmt forUpdate() {
        Token name = consume(TokenType.IDENTIFIER, "Expected a variable in loop update.");

        if (match(TokenType.INCREMENT)) {
            return new Increment(name, 1);
        }

        if (match(TokenType.DECREMENT)) {
            return new Increment(name, -1);
        }

        if (match(TokenType.ASSIGN)) {
            Expr value = expression();
            return new Assignment(name, value);
        }

        throw error(peek(), "Expected ++, --, or = in loop update.");
    }

    private Expr parseCondition() {
        consume(TokenType.LEFT_PARENTHESIS, "Expected '(' before condition.");
        Expr condition = expression();
        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after condition.");
        return condition;
    }

    private List<Stmt> block() {
        Token open = consume(TokenType.LEFT_BRACE, "Expected '{' to start block.");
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

        if (isAtEnd()) {
            throw error(peek(), "Expected '}' to close the block opened on line " + open.line + ".");
        }
        consume(TokenType.RIGHT_BRACE, "Expected '}' after block.");
        return statements;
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
            Token name = previous();
            Expr expr = match(TokenType.LEFT_PARENTHESIS) ? finishCall(name) : new Variable(name);

            while (match(TokenType.DOT)) {
                Token member = consume(TokenType.IDENTIFIER, "Expected field or method name after '.'.");
                if (match(TokenType.LEFT_PARENTHESIS)) {
                    CallExpr call = finishCall(member);
                    expr = new MethodCallExpr(expr, member, call.arguments);
                } else {
                    expr = new GetExpr(expr, member);
                }
            }

            return expr;
        }

        throw error(peek(), "Expected an expression.");
    }

    private CallExpr finishCall(Token callee) {
        List<Expr> arguments = new ArrayList<>();

        if (!check(TokenType.RIGHT_PARENTHESIS)) {
            do {
                arguments.add(expression());
            } while (match(TokenType.COMMA));
        }

        consume(TokenType.RIGHT_PARENTHESIS, "Expected ')' after arguments.");
        return new CallExpr(callee, arguments);
    }
    // =========================================================================
    // 5. TOKEN NAVIGATION & ERROR HELPERS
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

    private boolean matchType() {
        return match(TokenType.INT, TokenType.FLOAT, TokenType.BOOL, TokenType.STRING, TokenType.CACHE);
    }

    private boolean checkNext(TokenType type) {
        if (current + 1 >= tokens.size())
            return false;
        return tokens.get(current + 1).type == type;
    }

    private Token advance() {
        if (!isAtEnd())
            current++;
        return previous();
    }

    private boolean isAtEnd() {
        return peek().type == TokenType.EOF;
    }

    private Token peek() {
        return tokens.get(current);
    }

    private Token previous() {
        return tokens.get(current - 1);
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

    private boolean KeywordNoise(TokenType keywordType, String shorthand, String noiseWord) {
        if (match(keywordType)) {
            if (!isAtEnd() && peek().type == TokenType.IDENTIFIER && peek().lexeme.equals(noiseWord)) {
                advance(); // skip optional noise word if lexer didn't already strip it
            }
            return true;
        }
        if (!isAtEnd() && peek().type == TokenType.IDENTIFIER && peek().lexeme.equals(shorthand)) {
            advance(); // consume shorthand (e.g., 'lim' or 'snap')
            if (!isAtEnd() && peek().type == TokenType.IDENTIFIER && peek().lexeme.equals(noiseWord)) {
                advance(); // skip optional noise word (e.g., 'it' or 'shot')
            }
            return true;
        }
        return false;
    }

}
