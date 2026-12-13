package semantic;

import diagnostics.ClampzError;
import lexer.Token;
import lexer.TokenType;
import parser.Parser;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

// Stage 3 of CLAMPZ: checks the meaning of a program that is already syntactically correct.
// It walks the AST from the parser, applying one semantic rule (see RULES) to every kind of
// statement and expression, builds the symbol table, and tracks how each value in it changes.
// Like the parser, it reports every error it finds instead of stopping at the first one.
public class SemanticAnalyzer {

    // =========================================================================
    // 1. SEMANTIC RULES: one for every syntactic rule of the grammar
    // =========================================================================

    public record Rule(String id, String syntax, String rule) { }

    public static final List<Rule> RULES = List.of(
        new Rule("S1", "program -> declarations main",
            "There is exactly one main function, it returns int or void (or nothing), and takes no parameters."),
        new Rule("S2", "var_decl -> type id [limit (e, e)] [= expr] ;",
            "The name is not already declared in the same scope; the initializer's type matches the declared type "
            + "(an int may widen to float); variables must not be used inside their own initializer."),
        new Rule("S3", "limit (e, e)",
            "Only int and float variables can be clamped; both bounds are constant numbers and min <= max; "
            + "a constant initial value outside the limit is clamped (warning)."),
        new Rule("S4", "assignment -> id = expr ;",
            "The variable is declared; the value's type matches the variable's type; clamped variables keep their limit."),
        new Rule("S5", "increment -> id ++ | id -- ;",
            "The variable is declared and is an int or float."),
        new Rule("S6", "input -> read ( id ) ;",
            "The variable is declared and can hold input (int, float, bool or string)."),
        new Rule("S7", "output -> print ( expr ) ;",
            "Every variable in the expression is declared; the value is printable (not void, an object or a cache)."),
        new Rule("S8", "condition -> on ( expr ) block { on ( expr ) block } [ on block ]",
            "Each condition is bool; each branch is its own scope."),
        new Rule("S9", "loop -> for ( init ; expr ; update ) block",
            "The loop variable is scoped to the loop; the condition is bool; the update changes a declared int/float."),
        new Rule("S10", "stop ; | skip ;",
            "Only allowed inside a loop."),
        new Rule("S11", "func_decl -> func type id ( params ) block",
            "The name is unique; parameter names are unique; a non-void function should return a value (warning)."),
        new Rule("S12", "return [expr] ;",
            "The value's type matches the function's return type."),
        new Rule("S13", "call -> id ( args )",
            "The function is declared; the number and types of arguments match its parameters; "
            + "a void result is not used as a value."),
        new Rule("S14", "class_decl -> class id { fields methods }",
            "The class name is unique; field and method names are unique inside the class; fields follow S2/S3."),
        new Rule("S15", "create ( id , id ) ;",
            "The class is declared; the object name is not already declared in the scope."),
        new Rule("S16", "member -> expr . id [= expr]",
            "The object is declared, not destroyed, and has that field; an assigned value matches the field's type."),
        new Rule("S17", "method_call -> expr . id ( args )",
            "The object's class has that method; arguments follow S13."),
        new Rule("S18", "snapshot ( id , string ) ; | undo ( id ) ;",
            "The target is declared; undo needs an earlier snapshot of the same target (warning)."),
        new Rule("S19", "swap ( id , id ) ;",
            "Both are declared and have the same type."),
        new Rule("S20", "watch ( id ) block",
            "The watched name is a declared variable or object."),
        new Rule("S21", "persist ( id ) ;",
            "The target is a declared variable or object."),
        new Rule("S22", "destroy ( [id] ) ;",
            "The target is a declared object or class; a destroyed object cannot be used afterwards."),
        new Rule("S23", "expr -> expr op expr | op expr | literal | id | ( expr )",
            "+ - * / % ^ need numbers (+ also joins strings); < > <= >= need numbers; == != need comparable types; "
            + "&& || ! need bool; dividing by a constant 0 is an error; every name is declared."),
        new Rule("S24", "any declaration",
            "A variable, object or function that is declared but never used produces a warning.")
    );

    // =========================================================================
    // 2. STATE
    // =========================================================================

    private final SymbolTable table = new SymbolTable();
    private final List<ClampzError> errors = new ArrayList<>();
    private final List<ClampzError> warnings = new ArrayList<>();

    private Symbol currentFunction;   // function or method being analyzed; null outside
    private Symbol currentClass;      // class whose fields and methods are being analyzed
    private Symbol mainFunction;
    private int loopDepth;
    private int lastLine = 1;

    // While inside a branch, loop, watch or function body, code may run zero, one or many
    // times, so values computed there are not certain. 'uncertain' counts how deep we are.
    private int uncertain;
    private final Deque<String> contexts = new ArrayDeque<>();

    // A place that holds a value: a variable, or one field of one object
    private record Slot(String name, Supplier<Object> get, Consumer<Object> set) { }

    private record Saved(Slot slot, Object before) { }

    // Values changed inside the current branch/function, so they can be undone afterwards
    private final Deque<Map<String, Saved>> frames = new ArrayDeque<>();

    // The type of an expression and, when it can be worked out before running, its value
    private record Result(Type type, Object value) {
        static Result error() {
            return new Result(Type.ERROR, Value.unknown("error"));
        }
    }

    public SymbolTable getTable() {
        return table;
    }

    public List<ClampzError> getErrors() {
        return errors;
    }

    public List<ClampzError> getWarnings() {
        return warnings;
    }

    // =========================================================================
    // 3. ENTRY POINT
    // =========================================================================

    // Same order as the program runs: globals are set up, then main runs.
    // Classes and functions are declared first so they can be used before their definition.
    public void analyze(List<Parser.Stmt> program) {
        for (Parser.Stmt stmt : program) {
            if (stmt instanceof Parser.ClassDecl c) {
                declareClass(c);
            } else if (stmt instanceof Parser.FunctionDecl f) {
                declareFunction(f);
            }
        }
        for (Parser.Stmt stmt : program) {
            if (stmt instanceof Parser.VarDeclaration v) {
                declareVariable(v, Symbol.Kind.VARIABLE);
            }
        }
        for (Parser.Stmt stmt : program) {
            if (stmt instanceof Parser.ClassDecl c) {
                analyzeClass(c);
            }
        }
        Parser.FunctionDecl main = null;
        for (Parser.Stmt stmt : program) {
            if (stmt instanceof Parser.FunctionDecl f) {
                if (f.name.type == TokenType.MAIN) {
                    main = f;
                } else {
                    analyzeFunction(f);
                }
            }
        }
        if (main != null) {
            analyzeFunction(main);
        }

        // S24: unused globals and functions
        for (Symbol s : table.global.symbols.values()) {
            warnIfUnused(s);
            if (s.kind == Symbol.Kind.FUNCTION && !s.called && s != mainFunction) {
                warn(s.declaredAt, "Function '" + s.name + "' is declared but never called.");
            }
        }
    }

    // =========================================================================
    // 4. DECLARATIONS (S1, S2, S3, S11, S14)
    // =========================================================================

    // S14: class names are unique; methods are registered so they can be called anywhere
    private void declareClass(Parser.ClassDecl decl) {
        String name = decl.name.lexeme;
        Symbol existing = table.global.symbols.get(name);
        if (existing != null) {
            doubleDeclaration(decl.name, existing);
            return;
        }
        Symbol cls = new Symbol(name, Symbol.Kind.CLASS, Type.object(name), "global", decl.name);
        table.define(cls);
        for (Parser.FunctionDecl method : decl.methods) {
            Symbol m = functionSymbol(method, Symbol.Kind.METHOD, name);
            Symbol clash = cls.methods.get(m.name);
            if (clash != null) {
                doubleDeclaration(method.name, clash);
            } else {
                cls.methods.put(m.name, m);
            }
        }
    }

    // S1, S11: function names are unique; main returns int or void
    private void declareFunction(Parser.FunctionDecl decl) {
        Symbol f = functionSymbol(decl, Symbol.Kind.FUNCTION, "global");
        Symbol existing = table.global.symbols.get(f.name);
        if (existing != null) {
            if (decl.name.type != TokenType.MAIN) {
                doubleDeclaration(decl.name, existing);
            }
            return;
        }
        if (decl.name.type == TokenType.MAIN) {
            mainFunction = f;
            f.called = true;
            if (!f.untyped && f.type.kind != Type.Kind.INT && f.type.kind != Type.Kind.VOID) {
                error(decl.returnType, "Data type mismatch: main must return int or void, but is declared to return "
                    + f.type + ".");
            }
        }
        table.define(f);
    }

    private Symbol functionSymbol(Parser.FunctionDecl decl, Symbol.Kind kind, String scope) {
        Symbol f = new Symbol(decl.name.lexeme, kind, Type.fromToken(decl.returnType), scope, decl.name);
        f.untyped = decl.returnType == null;
        for (Parser.Parameter p : decl.parameters) {
            f.parameterTypes.add(Type.fromToken(p.type));
        }
        return f;
    }

    // S2, S3: variable, global and field declarations
    private Symbol declareVariable(Parser.VarDeclaration decl, Symbol.Kind kind) {
        Type type = Type.fromToken(decl.type);
        String name = decl.name.lexeme;
        lastLine = decl.name.line;

        // The initializer is checked first: a variable is not in scope inside its own initializer
        Result init = decl.initializer != null ? valueOf(decl.initializer) : null;

        Symbol existing = table.lookupLocal(name);
        if (existing != null) {
            doubleDeclaration(decl.name, existing);
            return existing;
        }
        Symbol outer = table.lookup(name);
        if (outer != null && kind == Symbol.Kind.VARIABLE && outer.isValueHolder()) {
            warn(decl.name, "Variable '" + name + "' hides another '" + name + "' declared on line "
                + outer.declaredAt.line + ".");
        }

        Symbol s = new Symbol(name, kind, type, table.scopeName(), decl.name);

        // S3: limit (min, max)
        if (decl.minLimit != null) {
            Result lo = valueOf(decl.minLimit);
            Result hi = valueOf(decl.maxLimit);
            if (!type.isNumeric()) {
                error(decl.name, "Data type mismatch: only int and float variables can have a limit, but '"
                    + name + "' is " + type + ".");
            } else if (!lo.type.isError() && !lo.type.isNumeric() || !hi.type.isError() && !hi.type.isNumeric()) {
                error(firstToken(decl.minLimit), "Data type mismatch: limit bounds must be numbers, but found "
                    + lo.type + " and " + hi.type + ".");
            } else if (lo.value instanceof Number a && hi.value instanceof Number b) {
                if (a.doubleValue() > b.doubleValue()) {
                    error(firstToken(decl.minLimit), "Invalid limit: the lower bound " + Value.number(a.doubleValue())
                        + " is greater than the upper bound " + Value.number(b.doubleValue()) + ".");
                } else {
                    s.min = a.doubleValue();
                    s.max = b.doubleValue();
                }
            } else if (!lo.type.isError() && !hi.type.isError()) {
                error(firstToken(decl.minLimit), "Invalid limit: the bounds of '" + name
                    + "' must be constant numbers known before the program runs.");
            }
        }

        // S2: the initial value must fit the declared type
        if (init != null) {
            if (!type.accepts(init.type)) {
                mismatch(decl.initializer, "cannot assign " + init.type + " to " + type + " "
                    + kind.name().toLowerCase() + " '" + name + "'.");
                s.value = Value.unknown("invalid initial value");
            } else {
                s.value = clampWithWarning(Value.coerce(init.value, type), s, decl.initializer, "initial value");
            }
            s.hasValue = true;
        } else {
            s.value = Value.unknown(type.kind == Type.Kind.CACHE ? "empty cache" : "declared without a value");
        }

        table.define(s);
        if (kind == Symbol.Kind.FIELD && currentClass != null) {
            currentClass.fields.put(name, s);
        }
        String target = kind == Symbol.Kind.FIELD && currentClass != null ? currentClass.name + "." + name : name;
        table.logChange(decl.name.line, target, null, s.value,
            (kind == Symbol.Kind.FIELD ? "field default" : "declared") + contextNote());
        return s;
    }

    // S14: fields, then method bodies, inside the class's own scope
    private void analyzeClass(Parser.ClassDecl decl) {
        Symbol cls = table.global.symbols.get(decl.name.lexeme);
        if (cls == null || cls.kind != Symbol.Kind.CLASS || cls.declaredAt != decl.name) {
            return; // a duplicate class, already reported
        }
        Symbol outerClass = currentClass;
        currentClass = cls;
        table.push(cls.name);
        for (Parser.VarDeclaration field : decl.fields) {
            declareVariable(field, Symbol.Kind.FIELD);
        }
        for (Symbol method : cls.methods.values()) {
            table.define(method);
        }
        for (Parser.FunctionDecl method : decl.methods) {
            if (cls.methods.get(method.name.lexeme) != null
                    && cls.methods.get(method.name.lexeme).declaredAt == method.name) {
                analyzeBody(cls.methods.get(method.name.lexeme), method);
            }
        }
        table.pop(); // fields and methods are not "unused" just because main doesn't touch them
        currentClass = outerClass;
    }

    private void analyzeFunction(Parser.FunctionDecl decl) {
        Symbol f = table.global.symbols.get(decl.name.lexeme);
        if (f == null || f.declaredAt != decl.name) {
            return; // a duplicate function, already reported
        }
        analyzeBody(f, decl);
    }

    // S11, S12: parameters and body of a function or method
    private void analyzeBody(Symbol f, Parser.FunctionDecl decl) {
        boolean isMain = f == mainFunction;
        Symbol outerFunction = currentFunction;
        int outerLoops = loopDepth;
        currentFunction = f;
        loopDepth = 0;
        table.push(f.name);

        // Except for main, a function may run any number of times, so its changes are not applied
        if (!isMain) {
            enterUncertain("inside " + (f.kind == Symbol.Kind.METHOD ? "method " : "function ") + f.name + "()");
            frames.push(new LinkedHashMap<>());
        }

        for (Parser.Parameter p : decl.parameters) {
            Symbol clash = table.lookupLocal(p.name.lexeme);
            if (clash != null) {
                doubleDeclaration(p.name, clash);
                continue;
            }
            Symbol param = new Symbol(p.name.lexeme, Symbol.Kind.PARAMETER, Type.fromToken(p.type),
                table.scopeName(), p.name);
            param.value = Value.unknown("parameter");
            param.hasValue = true;
            table.define(param);
        }

        analyzeStatements(decl.body);

        if (!isMain && !f.untyped && f.type.kind != Type.Kind.VOID && !containsReturn(decl.body)) {
            warn(decl.name, "Function '" + f.name + "' is declared to return " + f.type
                + " but has no return statement.");
        }

        closeScope();
        if (!isMain) {
            restore(frames.pop());
            exitUncertain();
        }
        currentFunction = outerFunction;
        loopDepth = outerLoops;
    }

    // =========================================================================
    // 5. STATEMENTS (one handler per statement rule)
    // =========================================================================

    private void analyzeStatements(List<Parser.Stmt> statements) {
        for (Parser.Stmt stmt : statements) {
            analyzeStatement(stmt);
        }
    }

    private void analyzeStatement(Parser.Stmt stmt) {
        if (stmt instanceof Parser.VarDeclaration s) {
            declareVariable(s, Symbol.Kind.VARIABLE);
        } else if (stmt instanceof Parser.Assignment s) {
            assignment(s);
        } else if (stmt instanceof Parser.Increment s) {
            increment(s);
        } else if (stmt instanceof Parser.ReadStatement s) {
            read(s);
        } else if (stmt instanceof Parser.PrintStatement s) {
            print(s);
        } else if (stmt instanceof Parser.Conditional s) {
            conditional(s);
        } else if (stmt instanceof Parser.ForLoop s) {
            forLoop(s);
        } else if (stmt instanceof Parser.LoopControl s) {
            loopControl(s);
        } else if (stmt instanceof Parser.ReturnStatement s) {
            returnStatement(s);
        } else if (stmt instanceof Parser.CallStatement s) {
            lastLine = s.call.callee.line;
            check(s.call);
        } else if (stmt instanceof Parser.MethodCallStatement s) {
            lastLine = s.call.method.line;
            check(s.call);
        } else if (stmt instanceof Parser.FieldAssignment s) {
            fieldAssignment(s);
        } else if (stmt instanceof Parser.CreateStatement s) {
            create(s);
        } else if (stmt instanceof Parser.PersistStatement s) {
            persist(s);
        } else if (stmt instanceof Parser.DestroyStatement s) {
            destroy(s);
        } else if (stmt instanceof Parser.SnapshotStatement s) {
            snapshot(s);
        } else if (stmt instanceof Parser.UndoStatement s) {
            undo(s);
        } else if (stmt instanceof Parser.SwapStatement s) {
            swap(s);
        } else if (stmt instanceof Parser.WatchStatement s) {
            watch(s);
        } else if (stmt instanceof Parser.FunctionDecl s) {
            error(s.name, "Functions can only be declared outside other functions.");
        } else if (stmt instanceof Parser.ClassDecl s) {
            error(s.name, "Classes can only be declared outside functions.");
        } else {
            throw new IllegalStateException("No semantic rule for " + stmt.getClass().getSimpleName());
        }
    }

    // S4
    private void assignment(Parser.Assignment stmt) {
        lastLine = stmt.name.line;
        Result value = valueOf(stmt.value);
        Symbol target = assignableVariable(stmt.name, "assigned");
        if (target == null) {
            return;
        }
        if (!target.type.accepts(value.type)) {
            mismatch(stmt.value, "cannot assign " + value.type + " to " + target.type + " "
                + target.kindText() + " '" + target.name + "'.");
            return;
        }
        target.hasValue = true;
        noteWrite(target);
        Object stored = clampWithWarning(Value.coerce(value.value, target.type), target, stmt.value, "value");
        if (target.kind == Symbol.Kind.FIELD && currentClass != null) {
            return; // a field of 'this' object inside a method: no single object to update
        }
        set(varSlot(target), stored, stmt.name.line, "assignment" + clampNote(value.value, stored));
    }

    // S5
    private void increment(Parser.Increment stmt) {
        lastLine = stmt.name.line;
        String op = stmt.amount > 0 ? "++" : "--";
        Symbol target = assignableVariable(stmt.name, "changed with '" + op + "'");
        if (target == null) {
            return;
        }
        target.used = true;
        if (!target.type.isNumeric() && !target.type.isError()) {
            error(stmt.name, "Data type mismatch: '" + op + "' needs an int or float variable, but '"
                + target.name + "' is " + target.type + ".");
            return;
        }
        noteWrite(target);
        if (target.kind == Symbol.Kind.FIELD && currentClass != null) {
            return;
        }
        Object before = target.value;
        Object after = Value.unknown("changed by " + op);
        if (before instanceof Integer i) {
            after = Value.clamp(i + stmt.amount, target);
        } else if (before instanceof Double d) {
            after = Value.clamp(d + stmt.amount, target);
        }
        target.hasValue = true;
        set(varSlot(target), after, stmt.name.line, op);
    }

    // S6
    private void read(Parser.ReadStatement stmt) {
        lastLine = stmt.name.line;
        Symbol target = assignableVariable(stmt.name, "read into");
        if (target == null) {
            return;
        }
        if (!target.type.isPrimitive() && !target.type.isError()) {
            error(stmt.name, "Data type mismatch: read() can only store input in an int, float, bool or string "
                + "variable, but '" + target.name + "' is " + describeType(target.type) + ".");
            return;
        }
        target.hasValue = true;
        noteWrite(target);
        if (target.kind == Symbol.Kind.FIELD && currentClass != null) {
            return;
        }
        set(varSlot(target), Value.unknown("user input"), stmt.name.line, "read()");
    }

    // S7
    private void print(Parser.PrintStatement stmt) {
        Token at = firstToken(stmt.expression);
        lastLine = at.line;
        Result value = valueOf(stmt.expression);
        if (value.type.kind == Type.Kind.OBJECT) {
            mismatch(stmt.expression, "print() cannot display the object '" + at.lexeme
                + "'. Print one of its fields instead.");
        } else if (value.type.kind == Type.Kind.CACHE) {
            mismatch(stmt.expression, "print() cannot display a cache.");
        }
    }

    // S8
    private void conditional(Parser.Conditional stmt) {
        int line = firstToken(stmt.branches.get(0).condition).line;
        lastLine = line;
        Map<String, Saved> changedInAnyBranch = new LinkedHashMap<>();
        for (Parser.Branch branch : stmt.branches) {
            if (branch.condition != null) {
                Result c = valueOf(branch.condition);
                if (c.type.kind != Type.Kind.BOOL && !c.type.isError()) {
                    mismatch(branch.condition, "the 'on' condition must be bool, but this is " + c.type + ".");
                }
            }
            String where = branch.condition == null ? "inside final 'on' branch, line " + line
                : "inside 'on' branch, line " + firstToken(branch.condition).line;
            enterUncertain(where);
            frames.push(new LinkedHashMap<>());
            table.push("on");
            analyzeStatements(branch.statements);
            closeScope();
            Map<String, Saved> changed = frames.pop();
            exitUncertain();
            // The next branch starts from the values before the 'on'
            restore(changed);
            changed.forEach(changedInAnyBranch::putIfAbsent);
        }
        for (Saved saved : changedInAnyBranch.values()) {
            set(saved.slot(), Value.unknown("depends on which 'on' branch runs"), line, "after 'on' (line " + line + ")");
        }
    }

    // S9
    private void forLoop(Parser.ForLoop stmt) {
        Token at = stmt.initializer != null ? statementToken(stmt.initializer)
            : stmt.condition != null ? firstToken(stmt.condition) : null;
        int line = at != null ? at.line : lastLine;
        lastLine = line;
        table.push("for");
        loopDepth++;

        if (stmt.initializer != null) {
            analyzeStatement(stmt.initializer);
        }

        // Anything the loop changes is only known when it runs
        List<Parser.Stmt> loopCode = new ArrayList<>(stmt.body);
        if (stmt.increment != null) {
            loopCode.add(stmt.increment);
        }
        for (Slot slot : writtenSlots(loopCode)) {
            if (Value.known(slot.get().get())) {
                set(slot, Value.unknown("changes inside the loop"), line, "for loop (line " + line + ")");
            }
        }

        enterUncertain("inside for loop, line " + line);
        frames.push(new LinkedHashMap<>());
        if (stmt.condition != null) {
            Result c = valueOf(stmt.condition);
            if (c.type.kind != Type.Kind.BOOL && !c.type.isError()) {
                mismatch(stmt.condition, "the for-loop condition must be bool, but this is " + c.type + ".");
            }
        }
        table.push("body");
        analyzeStatements(stmt.body);
        closeScope();
        if (stmt.increment != null) {
            analyzeStatement(stmt.increment);
        }
        Map<String, Saved> changed = frames.pop();
        exitUncertain();
        // The loop may have run any number of times
        for (Saved saved : changed.values()) {
            if (Value.known(saved.slot().get().get())) {
                set(saved.slot(), Value.unknown("changes inside the loop"), line, "after for loop (line " + line + ")");
            }
        }

        loopDepth--;
        closeScope();
    }

    // S10
    private void loopControl(Parser.LoopControl stmt) {
        lastLine = stmt.keyword.line;
        if (loopDepth == 0) {
            error(stmt.keyword, "'" + stmt.keyword.lexeme + "' can only be used inside a for loop.");
        }
    }

    // S12
    private void returnStatement(Parser.ReturnStatement stmt) {
        lastLine = stmt.keyword.line;
        if (stmt.value == null) {
            return; // a missing value is reported by the parser
        }
        Result value = valueOf(stmt.value);
        Symbol f = currentFunction;
        if (f == null || f.untyped || f.type.kind == Type.Kind.VOID) {
            return; // 'return' outside a function or a value from a void function: the parser reports these
        }
        if (!f.type.accepts(value.type)) {
            mismatch(stmt.value, "function '" + f.name + "' must return " + f.type + ", but this returns "
                + value.type + ".");
        }
    }

    // S16: obj.field = value;
    private void fieldAssignment(Parser.FieldAssignment stmt) {
        lastLine = stmt.field.line;
        Result object = check(stmt.object);
        Result value = valueOf(stmt.value);
        Symbol field = fieldOf(object.type, stmt.field, stmt.object);
        if (field == null) {
            return;
        }
        if (!field.type.accepts(value.type)) {
            mismatch(stmt.value, "cannot assign " + value.type + " to " + field.type + " field '"
                + object.type + "." + field.name + "'.");
            return;
        }
        Symbol obj = namedObject(stmt.object);
        Object stored = clampWithWarning(Value.coerce(value.value, field.type), field, stmt.value, "value");
        if (obj != null && obj.destroyedOnLine == 0) {
            set(fieldSlot(obj, field.name), stored, stmt.field.line, "field assignment" + clampNote(value.value, stored));
        }
    }

    // S15
    private void create(Parser.CreateStatement stmt) {
        lastLine = stmt.className.line;
        Symbol cls = table.lookup(stmt.className.lexeme);
        if (cls == null || cls.kind != Symbol.Kind.CLASS) {
            error(stmt.className, "Class not declared: '" + stmt.className.lexeme + "' is not a class."
                + suggestion(stmt.className.lexeme, Symbol.Kind.CLASS));
            return;
        }
        cls.used = true;
        Symbol existing = table.lookupLocal(stmt.instanceName.lexeme);
        if (existing != null) {
            doubleDeclaration(stmt.instanceName, existing);
            return;
        }
        Symbol obj = new Symbol(stmt.instanceName.lexeme, Symbol.Kind.OBJECT, cls.type, table.scopeName(),
            stmt.instanceName);
        for (Symbol field : cls.fields.values()) {
            obj.fieldValues.put(field.name, field.value);
        }
        obj.hasValue = true;
        table.define(obj);
        table.changes.add(new SymbolTable.Change(stmt.instanceName.line, obj.name, "-", obj.valueText(),
            "created as " + cls.name + contextNote()));
    }

    // S21
    private void persist(Parser.PersistStatement stmt) {
        lastLine = stmt.target.line;
        Symbol target = declaredTarget(stmt.target, "persist()");
        if (target != null && !target.isValueHolder() && target.kind != Symbol.Kind.OBJECT) {
            error(stmt.target, "Data type mismatch: persist() saves a variable or object, but '"
                + target.name + "' is " + withArticle(target.kindText()) + ".");
        }
    }

    // S22
    private void destroy(Parser.DestroyStatement stmt) {
        if (stmt.target == null) {
            for (Symbol s : table.all) {
                if (s.kind == Symbol.Kind.OBJECT && s.destroyedOnLine == 0) {
                    destroyObject(s, lastLine, "destroy()");
                }
            }
            return;
        }
        lastLine = stmt.target.line;
        Symbol target = table.lookup(stmt.target.lexeme);
        if (target == null) {
            error(stmt.target, "Object not declared: '" + stmt.target.lexeme + "' is not an object or class."
                + suggestion(stmt.target.lexeme, Symbol.Kind.OBJECT));
            return;
        }
        target.used = true;
        if (target.kind == Symbol.Kind.OBJECT) {
            if (target.destroyedOnLine > 0) {
                warn(stmt.target, "'" + target.name + "' was already destroyed on line " + target.destroyedOnLine + ".");
            } else {
                destroyObject(target, stmt.target.line, "destroy(" + target.name + ")");
            }
        } else if (target.kind == Symbol.Kind.CLASS) {
            for (Symbol s : table.all) {
                if (s.kind == Symbol.Kind.OBJECT && s.type.equals(target.type) && s.destroyedOnLine == 0) {
                    destroyObject(s, stmt.target.line, "destroy(" + target.name + ")");
                }
            }
        } else {
            error(stmt.target, "Data type mismatch: destroy() works on objects and classes, but '"
                + target.name + "' is " + describeType(target.type) + ".");
        }
    }

    private void destroyObject(Symbol obj, int line, String reason) {
        if (uncertain > 0) {
            return; // it may not happen, so later uses are not flagged
        }
        String before = obj.valueText();
        obj.destroyedOnLine = line;
        table.changes.add(new SymbolTable.Change(line, obj.name, before, "destroyed", reason));
    }

    // S18: snapshot(target, "label");
    private void snapshot(Parser.SnapshotStatement stmt) {
        lastLine = stmt.target.line;
        Symbol target = declaredTarget(stmt.target, "snapshot()");
        if (target == null) {
            return;
        }
        if (!target.isValueHolder() && target.kind != Symbol.Kind.OBJECT) {
            error(stmt.target, "Data type mismatch: snapshot() saves a variable or object, but '"
                + target.name + "' is " + withArticle(target.kindText()) + ".");
            return;
        }
        target.snapshotLabel = stmt.label.lexeme.replace("\"", "");
        if (target.kind == Symbol.Kind.OBJECT) {
            target.snapshotFields = new LinkedHashMap<>(target.fieldValues);
        } else {
            target.snapshotValue = target.value;
        }
        table.changes.add(new SymbolTable.Change(stmt.target.line, target.name, target.valueText(),
            target.valueText(), "snapshot '" + target.snapshotLabel + "' saved" + contextNote()));
    }

    // S18: undo(target);
    private void undo(Parser.UndoStatement stmt) {
        lastLine = stmt.target.line;
        Symbol target = declaredTarget(stmt.target, "undo()");
        if (target == null) {
            return;
        }
        if (target.snapshotLabel == null) {
            warn(stmt.target, "undo(" + target.name + ") has no earlier snapshot(" + target.name
                + ", ...), so there is nothing to restore.");
            return;
        }
        String reason = "undo: restored snapshot '" + target.snapshotLabel + "'";
        if (target.kind == Symbol.Kind.OBJECT) {
            for (Map.Entry<String, Object> e : target.snapshotFields.entrySet()) {
                set(fieldSlot(target, e.getKey()), e.getValue(), stmt.target.line, reason);
            }
        } else {
            noteWrite(target);
            set(varSlot(target), target.snapshotValue, stmt.target.line, reason);
        }
    }

    // S19
    private void swap(Parser.SwapStatement stmt) {
        lastLine = stmt.first.line;
        Symbol a = declaredTarget(stmt.first, "swap()");
        Symbol b = declaredTarget(stmt.second, "swap()");
        if (a == null || b == null) {
            return;
        }
        boolean aOk = a.isValueHolder() || a.kind == Symbol.Kind.OBJECT;
        boolean bOk = b.isValueHolder() || b.kind == Symbol.Kind.OBJECT;
        if (!aOk || !bOk) {
            error(aOk ? stmt.second : stmt.first, "Data type mismatch: swap() exchanges two variables or objects, but '"
                + (aOk ? b : a).name + "' is " + withArticle((aOk ? b : a).kindText()) + ".");
            return;
        }
        if (!a.type.equals(b.type)) {
            error(stmt.second, "Data type mismatch: swap() needs two values of the same type, but '" + a.name
                + "' is " + describeType(a.type) + " and '" + b.name + "' is " + describeType(b.type) + ".");
            return;
        }
        String reason = "swap(" + a.name + ", " + b.name + ")";
        if (a.kind == Symbol.Kind.OBJECT) {
            Map<String, Object> first = new LinkedHashMap<>(a.fieldValues);
            for (String field : first.keySet()) {
                Object other = b.fieldValues.get(field);
                set(fieldSlot(a, field), other, stmt.first.line, reason);
                set(fieldSlot(b, field), first.get(field), stmt.first.line, reason);
            }
        } else {
            noteWrite(a);
            noteWrite(b);
            Object first = a.value;
            set(varSlot(a), b.value, stmt.first.line, reason);
            set(varSlot(b), first, stmt.first.line, reason);
        }
    }

    // S20
    private void watch(Parser.WatchStatement stmt) {
        lastLine = stmt.target.line;
        Symbol target = declaredTarget(stmt.target, "watch()");
        if (target != null && !target.isValueHolder() && target.kind != Symbol.Kind.OBJECT) {
            error(stmt.target, "Data type mismatch: watch() needs a variable or object, but '"
                + target.name + "' is " + withArticle(target.kindText()) + ".");
        }
        // The body runs later, whenever the value changes
        enterUncertain("inside watch(" + stmt.target.lexeme + ")");
        frames.push(new LinkedHashMap<>());
        table.push("watch");
        analyzeStatements(stmt.body);
        closeScope();
        Map<String, Saved> changed = frames.pop();
        exitUncertain();
        restore(changed);
        for (Saved saved : changed.values()) {
            set(saved.slot(), Value.unknown("changes when " + stmt.target.lexeme + " changes"), stmt.target.line,
                "watch(" + stmt.target.lexeme + ")");
        }
    }

    // =========================================================================
    // 6. EXPRESSIONS (S13, S16, S17, S23)
    // =========================================================================

    // An expression used as a value: a void function call has no value
    private Result valueOf(Parser.Expr expr) {
        Result r = check(expr);
        if (r.type.kind == Type.Kind.VOID) {
            mismatch(expr, "'" + firstToken(expr).lexeme + "()' returns void, so it has no value to use here.");
            return Result.error();
        }
        return r;
    }

    private Result check(Parser.Expr expr) {
        if (expr instanceof Parser.Literal e) {
            return literal(e.value);
        }
        if (expr instanceof Parser.Variable e) {
            return variable(e.name);
        }
        if (expr instanceof Parser.Grouping e) {
            return check(e.expression);
        }
        if (expr instanceof Parser.Unary e) {
            return unary(e);
        }
        if (expr instanceof Parser.Binary e) {
            return binary(e);
        }
        if (expr instanceof Parser.CallExpr e) {
            return call(e);
        }
        if (expr instanceof Parser.GetExpr e) {
            return getField(e);
        }
        if (expr instanceof Parser.MethodCallExpr e) {
            return methodCall(e);
        }
        throw new IllegalStateException("No semantic rule for " + expr.getClass().getSimpleName());
    }

    private Result literal(Token token) {
        switch (token.type) {
            case INTEGER:
                try {
                    return new Result(Type.INT, Integer.parseInt(token.lexeme));
                } catch (NumberFormatException e) {
                    error(token, "Integer " + token.lexeme + " is too large for an int (maximum 2147483647).");
                    return Result.error();
                }
            case FLOAT_LITERAL:
                return new Result(Type.FLOAT, Double.parseDouble(token.lexeme));
            case STRING_LITERAL:
                return new Result(Type.STRING, token.lexeme.substring(1, token.lexeme.length() - 1));
            case BOOL_LITERAL:
                return new Result(Type.BOOL, token.lexeme.equals("true"));
            default:
                return Result.error();
        }
    }

    // A name used as a value
    private Result variable(Token name) {
        Symbol s = table.lookup(name.lexeme);
        if (s == null) {
            error(name, "Variable not declared: '" + name.lexeme + "' is used but never declared."
                + suggestion(name.lexeme, Symbol.Kind.VARIABLE));
            declarePlaceholder(name);
            return Result.error();
        }
        s.used = true;
        switch (s.kind) {
            case FUNCTION, METHOD -> {
                error(name, "Data type mismatch: '" + s.name + "' is a function. Call it with " + s.name + "(...).");
                return Result.error();
            }
            case CLASS -> {
                error(name, "Data type mismatch: '" + s.name + "' is a class, not a value. "
                    + "Create an object with create(" + s.name + ", name).");
                return Result.error();
            }
            case OBJECT -> {
                if (s.destroyedOnLine > 0) {
                    error(name, "Object '" + s.name + "' was destroyed on line " + s.destroyedOnLine
                        + " and can no longer be used.");
                    return Result.error();
                }
                return new Result(s.type, Value.unknown("object"));
            }
            default -> { }
        }
        if (!s.hasValue && s.kind == Symbol.Kind.VARIABLE && s.type.kind != Type.Kind.CACHE) {
            warn(name, "Variable '" + s.name + "' is used before it has been given a value.");
            s.hasValue = true; // warn once
        }
        if (s.kind == Symbol.Kind.FIELD && currentClass != null) {
            return new Result(s.type, Value.unknown("field of the current object"));
        }
        // Inside a function other than main, a global may have any value when it runs
        if (isGlobal(s) && currentFunction != null && currentFunction != mainFunction) {
            return new Result(s.type, Value.unknown("global read inside a function"));
        }
        return new Result(s.type, s.value);
    }

    private Result unary(Parser.Unary e) {
        Result right = valueOf(e.right);
        if (right.type.isError()) {
            return Result.error();
        }
        if (e.operator.type == TokenType.MINUS) {
            if (!right.type.isNumeric()) {
                error(e.operator, "Data type mismatch: '-' needs a number, but found " + describeType(right.type) + ".");
                return Result.error();
            }
            Object v = right.value instanceof Integer i ? (Object) (-i)
                : right.value instanceof Double d ? (Object) (-d) : right.value;
            return new Result(right.type, v);
        }
        if (right.type.kind != Type.Kind.BOOL) {
            error(e.operator, "Data type mismatch: '!' needs a bool, but found " + describeType(right.type) + ".");
            return Result.error();
        }
        return new Result(Type.BOOL, right.value instanceof Boolean b ? (Object) !b : right.value);
    }

    private Result binary(Parser.Binary e) {
        Result left = valueOf(e.left);
        Result right = valueOf(e.right);
        if (left.type.isError() || right.type.isError()) {
            return Result.error();
        }
        Token op = e.operator;
        String opText = "'" + op.lexeme + "'";
        Type l = left.type;
        Type r = right.type;

        switch (op.type) {
            case PLUS -> {
                if (l.kind == Type.Kind.STRING || r.kind == Type.Kind.STRING) {
                    if (!l.isPrimitive() || !r.isPrimitive()) {
                        error(op, "Data type mismatch: '+' cannot join " + describeType(l) + " and "
                            + describeType(r) + " into a string.");
                        return Result.error();
                    }
                    Object v = Value.known(left.value) && Value.known(right.value)
                        ? String.valueOf(left.value) + right.value : Value.unknown("computed at run time");
                    return new Result(Type.STRING, v);
                }
                return arithmetic(op, left, right, opText + " needs two numbers or a string");
            }
            case MINUS, MULTIPLY, DIVIDE, MODULO, POWER -> {
                return arithmetic(op, left, right, opText + " needs two numbers");
            }
            case LESS_THAN, LESS_EQUAL, GREATER_THAN, GREATER_EQUAL -> {
                if (!l.isNumeric() || !r.isNumeric()) {
                    error(op, "Data type mismatch: " + opText + " compares numbers, but found " + describeType(l)
                        + " and " + describeType(r) + ".");
                    return Result.error();
                }
                return new Result(Type.BOOL, foldComparison(op.type, left.value, right.value));
            }
            case EQUAL, NOT_EQUAL -> {
                boolean comparable = l.isNumeric() && r.isNumeric() || l.equals(r);
                if (!comparable) {
                    error(op, "Data type mismatch: cannot compare " + describeType(l) + " with " + describeType(r)
                        + " using " + opText + ".");
                    return Result.error();
                }
                Object v = Value.unknown("computed at run time");
                if (Value.known(left.value) && Value.known(right.value)) {
                    boolean same = left.value instanceof Number a && right.value instanceof Number b
                        ? a.doubleValue() == b.doubleValue() : left.value.equals(right.value);
                    v = op.type == TokenType.EQUAL ? same : !same;
                }
                return new Result(Type.BOOL, v);
            }
            case AND, OR -> {
                if (l.kind != Type.Kind.BOOL || r.kind != Type.Kind.BOOL) {
                    error(op, "Data type mismatch: " + opText + " needs two bool values, but found "
                        + describeType(l) + " and " + describeType(r) + ".");
                    return Result.error();
                }
                Object v = Value.unknown("computed at run time");
                if (left.value instanceof Boolean a && right.value instanceof Boolean b) {
                    v = op.type == TokenType.AND ? a && b : a || b;
                }
                return new Result(Type.BOOL, v);
            }
            default -> {
                error(op, "Unknown operator " + opText + ".");
                return Result.error();
            }
        }
    }

    // + - * / % ^ on numbers, with the same int/float rules the interpreter uses
    private Result arithmetic(Token op, Result left, Result right, String need) {
        if (!left.type.isNumeric() || !right.type.isNumeric()) {
            error(op, "Data type mismatch: " + need + ", but found " + describeType(left.type) + " and "
                + describeType(right.type) + ".");
            return Result.error();
        }
        boolean isFloat = left.type.kind == Type.Kind.FLOAT || right.type.kind == Type.Kind.FLOAT;
        Type type = isFloat ? Type.FLOAT : Type.INT;

        if ((op.type == TokenType.DIVIDE || op.type == TokenType.MODULO)
                && right.value instanceof Number n && n.doubleValue() == 0) {
            error(op, (op.type == TokenType.DIVIDE ? "Division" : "Modulo") + " by zero: the right side of '"
                + op.lexeme + "' is always 0.");
            return new Result(type, Value.unknown("division by zero"));
        }
        if (!(left.value instanceof Number a) || !(right.value instanceof Number b)) {
            return new Result(type, Value.unknown("computed at run time"));
        }
        double x = a.doubleValue();
        double y = b.doubleValue();
        Object v;
        switch (op.type) {
            case PLUS -> v = isFloat ? (Object) (x + y) : (Object) (a.intValue() + b.intValue());
            case MINUS -> v = isFloat ? (Object) (x - y) : (Object) (a.intValue() - b.intValue());
            case MULTIPLY -> v = isFloat ? (Object) (x * y) : (Object) (a.intValue() * b.intValue());
            case DIVIDE -> v = isFloat ? (Object) (x / y) : (Object) (a.intValue() / b.intValue());
            case MODULO -> v = isFloat ? (Object) (x % y) : (Object) (a.intValue() % b.intValue());
            default -> {
                double p = Math.pow(x, y);
                v = !isFloat && p == Math.rint(p) && Math.abs(p) <= Integer.MAX_VALUE ? (Object) (int) p : (Object) p;
                if (!(v instanceof Integer)) {
                    type = Type.FLOAT;
                }
            }
        }
        return new Result(type, v);
    }

    private Object foldComparison(TokenType op, Object left, Object right) {
        if (!(left instanceof Number a) || !(right instanceof Number b)) {
            return Value.unknown("computed at run time");
        }
        double x = a.doubleValue();
        double y = b.doubleValue();
        return switch (op) {
            case LESS_THAN -> x < y;
            case LESS_EQUAL -> x <= y;
            case GREATER_THAN -> x > y;
            default -> x >= y;
        };
    }

    // S13: f(args)
    private Result call(Parser.CallExpr e) {
        Symbol f = table.lookup(e.callee.lexeme);
        if (f == null || f.kind != Symbol.Kind.FUNCTION && f.kind != Symbol.Kind.METHOD) {
            for (Parser.Expr arg : e.arguments) {
                check(arg);
            }
            if (f == null) {
                error(e.callee, "Function not declared: '" + e.callee.lexeme + "' is called but never declared."
                    + suggestion(e.callee.lexeme, Symbol.Kind.FUNCTION));
            } else {
                f.used = true;
                error(e.callee, "Data type mismatch: '" + f.name + "' is " + withArticle(f.kindText())
                    + ", not a function, so it cannot be called.");
            }
            return Result.error();
        }
        f.called = true;
        checkArguments(f, e.arguments, e.callee);
        if (f.kind == Symbol.Kind.FUNCTION) {
            for (String global : f.writesGlobals) {
                Symbol g = table.global.symbols.get(global);
                if (g != null && isGlobalVisible(g)) {
                    noteWrite(g);
                    set(varSlot(g), Value.unknown("changed by " + f.name + "()"), e.callee.line,
                        "call to " + f.name + "()");
                }
            }
        } else if (currentFunction != null) {
            currentFunction.writesFields.addAll(f.writesFields);
        }
        return new Result(f.untyped ? Type.VOID : f.type, Value.unknown("returned by " + f.name + "()"));
    }

    // S16: obj.field
    private Result getField(Parser.GetExpr e) {
        Result object = check(e.object);
        Symbol field = fieldOf(object.type, e.name, e.object);
        if (field == null) {
            return Result.error();
        }
        Symbol obj = namedObject(e.object);
        Object v = obj != null && obj.fieldValues.containsKey(field.name) && !insideFunction()
            ? obj.fieldValues.get(field.name) : Value.unknown("object field");
        return new Result(field.type, v);
    }

    // S17: obj.method(args)
    private Result methodCall(Parser.MethodCallExpr e) {
        Result object = check(e.object);
        if (object.type.isError()) {
            for (Parser.Expr arg : e.arguments) {
                check(arg);
            }
            return Result.error();
        }
        if (object.type.kind != Type.Kind.OBJECT) {
            error(e.method, "Data type mismatch: '" + firstToken(e.object).lexeme + "' is "
                + describeType(object.type) + ", not an object, so it has no method '" + e.method.lexeme + "'.");
            return Result.error();
        }
        Symbol cls = table.global.symbols.get(object.type.className);
        Symbol method = cls == null ? null : cls.methods.get(e.method.lexeme);
        if (method == null) {
            for (Parser.Expr arg : e.arguments) {
                check(arg);
            }
            error(e.method, "Method not declared: class '" + object.type.className + "' has no method '"
                + e.method.lexeme + "'." + memberSuggestion(e.method.lexeme, cls == null ? null : cls.methods));
            return Result.error();
        }
        method.called = true;
        checkArguments(method, e.arguments, e.method);
        Symbol obj = namedObject(e.object);
        if (obj != null) {
            for (String field : method.writesFields) {
                set(fieldSlot(obj, field), Value.unknown("changed by " + method.name + "()"), e.method.line,
                    "call to " + obj.name + "." + method.name + "()");
            }
        }
        return new Result(method.untyped ? Type.VOID : method.type, Value.unknown("returned by " + method.name + "()"));
    }

    private void checkArguments(Symbol f, List<Parser.Expr> args, Token at) {
        List<Result> values = new ArrayList<>();
        for (Parser.Expr arg : args) {
            values.add(valueOf(arg));
        }
        int expected = f.parameterTypes.size();
        if (args.size() != expected) {
            error(at, "Wrong number of arguments: '" + f.name + "' expects " + expected + " argument"
                + (expected == 1 ? "" : "s") + " but got " + args.size() + ".");
            return;
        }
        for (int i = 0; i < expected; i++) {
            Type param = f.parameterTypes.get(i);
            if (!param.accepts(values.get(i).type)) {
                mismatch(args.get(i), "argument " + (i + 1) + " of '" + f.name + "' must be " + param
                    + ", but found " + values.get(i).type + ".");
            }
        }
    }

    // The field 'name' of an object of the given type, or null after reporting why not
    private Symbol fieldOf(Type objectType, Token name, Parser.Expr objectExpr) {
        if (objectType.isError()) {
            return null;
        }
        if (objectType.kind != Type.Kind.OBJECT) {
            error(name, "Data type mismatch: '" + firstToken(objectExpr).lexeme + "' is " + describeType(objectType)
                + ", not an object, so it has no field '" + name.lexeme + "'.");
            return null;
        }
        Symbol cls = table.global.symbols.get(objectType.className);
        Symbol field = cls == null ? null : cls.fields.get(name.lexeme);
        if (field == null) {
            error(name, "Field not declared: class '" + objectType.className + "' has no field '" + name.lexeme + "'."
                + memberSuggestion(name.lexeme, cls == null ? null : cls.fields));
        }
        return field;
    }

    // =========================================================================
    // 7. VALUE TRACKING (changes in symbol table values)
    // =========================================================================

    private Slot varSlot(Symbol s) {
        return new Slot(s.name, () -> s.value, v -> s.value = v);
    }

    private Slot fieldSlot(Symbol obj, String field) {
        return new Slot(obj.name + "." + field, () -> obj.fieldValues.get(field), v -> obj.fieldValues.put(field, v));
    }

    // Change a value, remember the old one for the enclosing branch/function, and log it
    private void set(Slot slot, Object value, int line, String reason) {
        Object before = slot.get().get();
        if (!frames.isEmpty()) {
            frames.peek().putIfAbsent(slot.name(), new Saved(slot, before));
        }
        slot.set().accept(value);
        table.logChange(line, slot.name(), before, value, reason + contextNote());
    }

    private void restore(Map<String, Saved> changed) {
        for (Saved saved : changed.values()) {
            saved.slot().set().accept(saved.before());
        }
    }

    private void enterUncertain(String where) {
        uncertain++;
        contexts.push(where);
    }

    private void exitUncertain() {
        uncertain--;
        contexts.pop();
    }

    private String contextNote() {
        return contexts.isEmpty() ? "" : " [" + contexts.peek() + "]";
    }

    // Record which globals and fields a function changes, so calls to it can update the table
    private void noteWrite(Symbol target) {
        if (currentFunction == null || currentFunction == mainFunction) {
            return;
        }
        if (isGlobal(target)) {
            currentFunction.writesGlobals.add(target.name);
        } else if (target.kind == Symbol.Kind.FIELD) {
            currentFunction.writesFields.add(target.name);
        }
    }

    // Every variable or field the given statements might change, for loops
    private List<Slot> writtenSlots(List<Parser.Stmt> statements) {
        Map<String, Slot> slots = new LinkedHashMap<>();
        collectWrites(statements, slots);
        return new ArrayList<>(slots.values());
    }

    private void collectWrites(List<Parser.Stmt> statements, Map<String, Slot> slots) {
        for (Parser.Stmt stmt : statements) {
            Token name = null;
            if (stmt instanceof Parser.Assignment s) {
                name = s.name;
            } else if (stmt instanceof Parser.Increment s) {
                name = s.name;
            } else if (stmt instanceof Parser.ReadStatement s) {
                name = s.name;
            } else if (stmt instanceof Parser.UndoStatement s) {
                name = s.target;
            } else if (stmt instanceof Parser.SwapStatement s) {
                addSlot(s.first, slots);
                name = s.second;
            } else if (stmt instanceof Parser.FieldAssignment s) {
                Symbol obj = namedObject(s.object);
                if (obj != null) {
                    Slot slot = fieldSlot(obj, s.field.lexeme);
                    slots.putIfAbsent(slot.name(), slot);
                }
            } else if (stmt instanceof Parser.Conditional s) {
                for (Parser.Branch b : s.branches) {
                    collectWrites(b.statements, slots);
                }
            } else if (stmt instanceof Parser.ForLoop s) {
                collectWrites(s.body, slots);
                if (s.increment != null) {
                    collectWrites(List.of(s.increment), slots);
                }
            } else if (stmt instanceof Parser.WatchStatement s) {
                collectWrites(s.body, slots);
            } else if (stmt instanceof Parser.CallStatement s) {
                Symbol f = table.lookup(s.call.callee.lexeme);
                if (f != null && f.kind == Symbol.Kind.FUNCTION) {
                    for (String g : f.writesGlobals) {
                        Symbol global = table.global.symbols.get(g);
                        if (global != null) {
                            slots.putIfAbsent(g, varSlot(global));
                        }
                    }
                }
            }
            if (name != null) {
                addSlot(name, slots);
            }
        }
    }

    private void addSlot(Token name, Map<String, Slot> slots) {
        Symbol s = table.lookup(name.lexeme);
        if (s == null) {
            return;
        }
        if (s.isValueHolder() && !(s.kind == Symbol.Kind.FIELD && currentClass != null)) {
            slots.putIfAbsent(s.name, varSlot(s));
        } else if (s.kind == Symbol.Kind.OBJECT) {
            for (String field : s.fieldValues.keySet()) {
                Slot slot = fieldSlot(s, field);
                slots.putIfAbsent(slot.name(), slot);
            }
        }
    }

    // A known number outside a clamped slot's limit is clamped; warn so the programmer knows
    private Object clampWithWarning(Object value, Symbol slot, Parser.Expr expr, String what) {
        Object clamped = Value.clamp(value, slot);
        if (Value.known(value) && clamped != value && !clamped.equals(value)) {
            warn(firstToken(expr), "The " + what + " " + Value.show(value) + " is outside the limit " + slot.limitText()
                + " of '" + slot.name + "', so it is clamped to " + Value.show(clamped) + ".");
        }
        return clamped;
    }

    private static String clampNote(Object raw, Object stored) {
        return Value.known(raw) && !raw.equals(stored) && raw instanceof Number && stored instanceof Number
            && ((Number) raw).doubleValue() != ((Number) stored).doubleValue()
            ? ", clamped from " + Value.show(raw) : "";
    }

    // =========================================================================
    // 8. LOOKUP HELPERS
    // =========================================================================

    // The variable named by an assignment target, or null after reporting why it can't be assigned
    private Symbol assignableVariable(Token name, String action) {
        Symbol s = table.lookup(name.lexeme);
        if (s == null) {
            error(name, "Variable not declared: '" + name.lexeme + "' is " + action + " but never declared."
                + suggestion(name.lexeme, Symbol.Kind.VARIABLE));
            declarePlaceholder(name);
            return null;
        }
        if (!s.isValueHolder()) {
            String fix = s.kind == Symbol.Kind.OBJECT ? " Change one of its fields instead, e.g. " + s.name + ".field = ..." : "";
            error(name, "Data type mismatch: '" + s.name + "' is " + withArticle(s.kindText()) + ", not a variable, so it cannot be "
                + action + "." + fix);
            return null;
        }
        return s;
    }

    // A declared variable/object for the special statements; marks it used
    private Symbol declaredTarget(Token name, String statement) {
        Symbol s = table.lookup(name.lexeme);
        if (s == null) {
            error(name, "Variable not declared: '" + name.lexeme + "' is used in " + statement
                + " but never declared." + suggestion(name.lexeme, Symbol.Kind.VARIABLE));
            declarePlaceholder(name);
            return null;
        }
        s.used = true;
        if (s.kind == Symbol.Kind.OBJECT && s.destroyedOnLine > 0) {
            error(name, "Object '" + s.name + "' was destroyed on line " + s.destroyedOnLine
                + " and can no longer be used.");
            return null;
        }
        return s;
    }

    // The object symbol when an expression is just an object's name
    private Symbol namedObject(Parser.Expr expr) {
        if (expr instanceof Parser.Variable v) {
            Symbol s = table.lookup(v.name.lexeme);
            if (s != null && s.kind == Symbol.Kind.OBJECT) {
                return s;
            }
        }
        return null;
    }

    private boolean isGlobal(Symbol s) {
        return table.global.symbols.get(s.name) == s;
    }

    private boolean isGlobalVisible(Symbol g) {
        return table.lookup(g.name) == g;
    }

    private boolean insideFunction() {
        return currentFunction != null && currentFunction != mainFunction;
    }

    private static boolean containsReturn(List<Parser.Stmt> statements) {
        for (Parser.Stmt stmt : statements) {
            if (stmt instanceof Parser.ReturnStatement) {
                return true;
            }
            if (stmt instanceof Parser.Conditional c) {
                for (Parser.Branch b : c.branches) {
                    if (containsReturn(b.statements)) return true;
                }
            } else if (stmt instanceof Parser.ForLoop f && containsReturn(f.body)) {
                return true;
            } else if (stmt instanceof Parser.WatchStatement w && containsReturn(w.body)) {
                return true;
            }
        }
        return false;
    }

    // S24: close a scope, warning about anything in it that was never used
    private void closeScope() {
        SymbolTable.Scope closed = table.pop();
        for (Symbol s : closed.symbols.values()) {
            warnIfUnused(s);
        }
    }

    private void warnIfUnused(Symbol s) {
        if (s.used) {
            return;
        }
        if (s.kind == Symbol.Kind.VARIABLE) {
            warn(s.declaredAt, "Variable '" + s.name + "' is declared but never used.");
        } else if (s.kind == Symbol.Kind.OBJECT) {
            warn(s.declaredAt, "Object '" + s.name + "' is created but never used.");
        }
    }

    // ---------- "Did you mean ...?" for undeclared names ----------

    private String suggestion(String name, Symbol.Kind wanted) {
        if (name.length() < 3) {
            return ""; // one- and two-letter names are too short to guess a typo reliably
        }
        String best = null;
        int bestDistance = 3;
        for (SymbolTable.Scope s = table.current(); s != null; s = s.parent) {
            for (Symbol candidate : s.symbols.values()) {
                boolean fits = switch (wanted) {
                    case FUNCTION -> candidate.kind == Symbol.Kind.FUNCTION || candidate.kind == Symbol.Kind.METHOD;
                    case CLASS -> candidate.kind == Symbol.Kind.CLASS;
                    case OBJECT -> candidate.kind == Symbol.Kind.OBJECT || candidate.kind == Symbol.Kind.CLASS;
                    default -> candidate.isValueHolder() || candidate.kind == Symbol.Kind.OBJECT;
                };
                int d = editDistance(name, candidate.name);
                if (fits && d < bestDistance && d <= Math.max(1, name.length() / 3)) {
                    best = candidate.name;
                    bestDistance = d;
                }
            }
        }
        return best == null ? "" : " Did you mean '" + best + "'?";
    }

    private String memberSuggestion(String name, Map<String, Symbol> members) {
        if (members == null) {
            return "";
        }
        for (String candidate : members.keySet()) {
            if (editDistance(name, candidate) <= Math.max(1, name.length() / 3)) {
                return " Did you mean '" + candidate + "'?";
            }
        }
        return "";
    }

    private static int editDistance(String a, String b) {
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
            }
        }
        return d[a.length()][b.length()];
    }

    // =========================================================================
    // 9. ERROR REPORTING
    // =========================================================================

    private void error(Token at, String message) {
        if (at == null) {
            at = new Token(TokenType.EOF, "", lastLine, 1, null, null);
        }
        for (ClampzError e : errors) {
            if (e.line == at.line && e.column == at.column) {
                return; // one error per position: the first is the real cause
            }
        }
        errors.add(new ClampzError(ClampzError.Stage.SEMANTIC, at.line, at.column, message));
    }

    private void mismatch(Parser.Expr expr, String message) {
        error(firstToken(expr), "Data type mismatch: " + message);
    }

    private void warn(Token at, String message) {
        for (ClampzError w : warnings) {
            if (w.line == at.line && w.column == at.column && w.detail.equals(message)) {
                return;
            }
        }
        warnings.add(new ClampzError(ClampzError.Stage.WARNING, at.line, at.column, message));
    }

    private void doubleDeclaration(Token at, Symbol existing) {
        error(at, "Double declaration: '" + at.lexeme + "' is already declared as " + withArticle(existing.kindText())
            + " on line " + existing.declaredAt.line + ".");
    }

    private static String withArticle(String noun) {
        return ("aeiou".indexOf(noun.charAt(0)) >= 0 ? "an " : "a ") + noun;
    }

    // Error recovery: after reporting an undeclared name, declare it with the error type in the
    // current scope, so its other uses don't repeat the same error or cause type mismatches
    private void declarePlaceholder(Token name) {
        Symbol placeholder = new Symbol(name.lexeme, Symbol.Kind.VARIABLE, Type.ERROR, table.scopeName(), name);
        placeholder.used = true;
        placeholder.hasValue = true;
        placeholder.value = Value.unknown("undeclared");
        table.current().symbols.put(name.lexeme, placeholder);
    }

    private static String describeType(Type type) {
        return switch (type.kind) {
            case OBJECT -> "an object of class " + type.className;
            case INT -> "an int";
            case CACHE -> "a cache";
            case VOID -> "void";
            default -> "a " + type;
        };
    }

    // Where an expression starts, for error positions
    static Token firstToken(Parser.Expr expr) {
        if (expr instanceof Parser.Literal e) return e.value;
        if (expr instanceof Parser.Variable e) return e.name;
        if (expr instanceof Parser.Grouping e) return firstToken(e.expression);
        if (expr instanceof Parser.Unary e) return e.operator;
        if (expr instanceof Parser.Binary e) return firstToken(e.left);
        if (expr instanceof Parser.CallExpr e) return e.callee;
        if (expr instanceof Parser.GetExpr e) return firstToken(e.object);
        if (expr instanceof Parser.MethodCallExpr e) return firstToken(e.object);
        return new Token(TokenType.EOF, "", 1, 1, null, null);
    }

    private static Token statementToken(Parser.Stmt stmt) {
        if (stmt instanceof Parser.VarDeclaration s) return s.name;
        if (stmt instanceof Parser.Assignment s) return s.name;
        if (stmt instanceof Parser.Increment s) return s.name;
        return null;
    }
}
