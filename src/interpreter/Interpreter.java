
package interpreter;

import parser.Parser;
import lexer.Token;
import lexer.TokenType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Interpreter {

    // Stores declared variables and their values
    private final Map<String, Object> variables = new HashMap<>();

    // Set up the global variables, then run main
    public void interpret(List<Parser.Stmt> statements) {
        Parser.FunctionDecl main = null;

        for (Parser.Stmt statement : statements) {
            // Classes and functions are definitions, not code to run on their own
            if (statement instanceof Parser.FunctionDecl) {
                Parser.FunctionDecl function = (Parser.FunctionDecl) statement;
                if (function.name.type == TokenType.MAIN) {
                    main = function;
                }
                continue;
            }
            if (statement instanceof Parser.ClassDecl) {
                continue;
            }
            execute(statement);
        }

        if (main == null) {
            throw new RuntimeException("The program has no 'main' function to run.");
        }

        try {
            for (Parser.Stmt statement : main.body) {
                execute(statement);
            }
        } catch (ReturnSignal done) {
            // 'return' in main ends the program
        }
    }

    // Execute an individual statement
    private void execute(Parser.Stmt statement) {

        if (statement instanceof Parser.VarDeclaration) {
            executeVarDeclaration((Parser.VarDeclaration) statement);

        } else if (statement instanceof Parser.PrintStatement) {
            executePrint((Parser.PrintStatement) statement);

        } else if (statement instanceof Parser.Assignment) {
            executeAssignment((Parser.Assignment) statement);

        } else if (statement instanceof Parser.Conditional) {
            executeConditional((Parser.Conditional) statement);
        } else if (statement instanceof Parser.ForLoop) {
            executeForLoop((Parser.ForLoop) statement);

        } else if (statement instanceof Parser.Increment) {
            executeIncrement((Parser.Increment) statement);

        } else if (statement instanceof Parser.LoopControl) {
            executeLoopControl((Parser.LoopControl) statement);

        } else if (statement instanceof Parser.ReturnStatement) {
            throw new ReturnSignal();
        } else {
            throw new RuntimeException("Unknown statement.");
        }
    }

    private static class StopSignal extends RuntimeException {
    }

    private static class SkipSignal extends RuntimeException {
    }

    private static class ReturnSignal extends RuntimeException {
    }

    // Execute a for loop
    private void executeForLoop(Parser.ForLoop loop) {

        // Run initialization once
        if (loop.initializer != null) {
            execute(loop.initializer);
        }

        // Repeat while the condition is true
        while (loop.condition == null ||
                Boolean.TRUE.equals(evaluate(loop.condition))) {

            try {
                executeBlock(loop.body);

            } catch (SkipSignal signal) {
                // Skip the remaining body and continue to the update

            } catch (StopSignal signal) {
                // Stop the loop immediately
                break;
            }

            // Run increment/update after each iteration
            if (loop.increment != null) {
                execute(loop.increment);
            }
        }
    }

    // Execute i++ or i--
    private void executeIncrement(Parser.Increment statement) {

        String name = statement.name.lexeme;

        if (!variables.containsKey(name)) {
            throw runtimeError(
                    statement.name,
                    "Undefined variable '" + name + "'.");
        }

        Object value = variables.get(name);

        if (!(value instanceof Number)) {
            throw runtimeError(
                    statement.name,
                    "Increment and decrement require a numeric variable.");
        }

        Number number = (Number) value;

        Object updatedValue;

        if (number instanceof Integer) {
            updatedValue = number.intValue() + statement.amount;
        } else {
            updatedValue = number.doubleValue() + statement.amount;
        }

        checkType(variableTypes.get(name), updatedValue);

        variables.put(name, updatedValue);
    }

    // Execute stop and skip
    private void executeLoopControl(Parser.LoopControl statement) {

        if (statement.shouldStop) {
            throw new StopSignal();
        }

        throw new SkipSignal();
    }

    private void executeConditional(Parser.Conditional conditional) {

        for (Parser.Branch branch : conditional.branches) {

            // An else branch has no condition
            if (branch.condition == null) {
                executeBlock(branch.statements);
                return;
            }

            Object result = evaluate(branch.condition);

            if (!(result instanceof Boolean)) {
                throw new RuntimeException(
                        "Conditional expression must evaluate to a boolean.");
            }

            // Execute the first branch whose condition is true
            if ((Boolean) result) {
                executeBlock(branch.statements);
                return;
            }
        }
    }

    // Execute all statements inside a block
    private void executeBlock(List<Parser.Stmt> statements) {

        for (Parser.Stmt statement : statements) {
            execute(statement);
        }
    }

    // Variable declaration
    private void executeVarDeclaration(Parser.VarDeclaration statement) {

        String name = statement.name.lexeme;

        if (variables.containsKey(name)) {
            throw runtimeError(statement.name, "Variable '" + name + "' is already declared.");
        }

        Object value = null;

        if (statement.initializer != null) {
            value = evaluate(statement.initializer);
        }

        // Check whether the value matches the declared type
        if (value != null) {
            checkType(statement.type, value);
        }

        variables.put(name, value);
        variableTypes.put(name, statement.type.type);
    }

    // Print statement
    private void executePrint(Parser.PrintStatement statement) {

        Object value = evaluate(statement.expression);

        System.out.println(value);
    }

    // Assignment statement
    private void executeAssignment(Parser.Assignment statement) {

        String name = statement.name.lexeme;

        if (!variables.containsKey(name)) {
            throw runtimeError(statement.name, "Undefined variable '" + name + "'.");
        }

        Object value = evaluate(statement.value);

        // Find the variable's original declared type
        TokenType declaredType = findDeclaredType(name);

        if (value != null) {
            checkType(declaredType, value);
        }

        variables.put(name, value);
    }

    // Find the declared type of a variable
    // This will be improved when we add a proper symbol table
    private TokenType findDeclaredType(String name) {

        // Current implementation uses the declaration information
        // stored separately in variableTypes.
        return variableTypes.get(name);
    }

    private final Map<String, TokenType> variableTypes = new HashMap<>();

    // Check variable types
    private void checkType(Token type, Object value) {
        checkType(type.type, value);
    }

    // Check whether a value matches its declared type
    private void checkType(TokenType expected, Object value) {

        if (expected == TokenType.INT && !(value instanceof Integer)) {
            throw new RuntimeException("Expected an integer value.");
        }

        if (expected == TokenType.FLOAT &&
                !(value instanceof Double || value instanceof Integer)) {
            throw new RuntimeException("Expected a floating-point value.");
        }

        if (expected == TokenType.BOOL && !(value instanceof Boolean)) {
            throw new RuntimeException("Expected a boolean value.");
        }

        if (expected == TokenType.STRING && !(value instanceof String)) {
            throw new RuntimeException("Expected a string value.");
        }
    }

    // Evaluate an expression
    private Object evaluate(Parser.Expr expression) {

        if (expression instanceof Parser.Literal) {
            return evaluateLiteral((Parser.Literal) expression);

        } else if (expression instanceof Parser.Variable) {
            return evaluateVariable((Parser.Variable) expression);

        } else if (expression instanceof Parser.Grouping) {
            return evaluate(((Parser.Grouping) expression).expression);

        } else if (expression instanceof Parser.Unary) {
            return evaluateUnary((Parser.Unary) expression);

        } else if (expression instanceof Parser.Binary) {
            return evaluateBinary((Parser.Binary) expression);
        }

        throw new RuntimeException("Unknown expression.");
    }

    // Convert literal tokens into Java values
    private Object evaluateLiteral(Parser.Literal expression) {

        Token token = expression.value;

        switch (token.type) {

            case INTEGER:
                return Integer.parseInt(token.lexeme);

            case FLOAT_LITERAL:
                return Double.parseDouble(token.lexeme);

            case STRING_LITERAL:
                return token.lexeme.substring(1, token.lexeme.length() - 1);

            case BOOL_LITERAL:
                return token.lexeme.equals("true");

            default:
                throw runtimeError(token, "Invalid literal.");
        }
    }

    // Retrieve a variable's value
    private Object evaluateVariable(Parser.Variable expression) {

        String name = expression.name.lexeme;

        if (!variables.containsKey(name)) {
            throw runtimeError(expression.name, "Undefined variable '" + name + "'.");
        }

        Object value = variables.get(name);

        if (value == null) {
            throw runtimeError(expression.name, "Variable '" + name + "' has no value.");
        }

        return value;
    }

    // Evaluate unary operators
    private Object evaluateUnary(Parser.Unary expression) {

        Object right = evaluate(expression.right);

        switch (expression.operator.type) {

            case MINUS:
                if (right instanceof Integer) {
                    return -(Integer) right;
                }

                if (right instanceof Double) {
                    return -(Double) right;
                }

                throw runtimeError(expression.operator, "Unary '-' requires a number.");

            case NOT:
                if (right instanceof Boolean) {
                    return !(Boolean) right;
                }

                throw runtimeError(expression.operator, "'!' requires a boolean.");

            default:
                throw runtimeError(expression.operator, "Unknown unary operator.");
        }
    }

    // Evaluate binary operators

    private Object evaluateBinary(Parser.Binary expression) {

        Object left = evaluate(expression.left);
        Token operator = expression.operator;

        // Logical AND: short-circuit evaluation
        if (operator.type == TokenType.AND) {
            if (!(left instanceof Boolean)) {
                throw runtimeError(operator, "'&&' requires boolean values.");
            }

            if (!(Boolean) left) {
                return false;
            }

            Object right = evaluate(expression.right);

            if (!(right instanceof Boolean)) {
                throw runtimeError(operator, "'&&' requires boolean values.");
            }

            return (Boolean) right;
        }

        // Logical OR: short-circuit evaluation
        if (operator.type == TokenType.OR) {
            if (!(left instanceof Boolean)) {
                throw runtimeError(operator, "'||' requires boolean values.");
            }

            if ((Boolean) left) {
                return true;
            }

            Object right = evaluate(expression.right);

            if (!(right instanceof Boolean)) {
                throw runtimeError(operator, "'||' requires boolean values.");
            }

            return (Boolean) right;
        }

        Object right = evaluate(expression.right);

        // Equality operators
        if (operator.type == TokenType.EQUAL ||
                operator.type == TokenType.NOT_EQUAL) {

            boolean equal;

            if (left instanceof Number && right instanceof Number) {
                equal = ((Number) left).doubleValue() == ((Number) right).doubleValue();
            } else {
                equal = left.equals(right);
            }

            return operator.type == TokenType.EQUAL ? equal : !equal;
        }

        // String concatenation
        if (operator.type == TokenType.PLUS &&
                (left instanceof String || right instanceof String)) {
            return String.valueOf(left) + String.valueOf(right);
        }

        // Remaining operators require numbers
        if (!(left instanceof Number) || !(right instanceof Number)) {
            throw runtimeError(operator, "Operator requires numeric values.");
        }

        Number a = (Number) left;
        Number b = (Number) right;

        double x = a.doubleValue();
        double y = b.doubleValue();

        boolean useDouble = left instanceof Double || right instanceof Double;

        // Relational operators
        switch (operator.type) {

            case GREATER_THAN:
                return x > y;

            case LESS_THAN:
                return x < y;

            case GREATER_EQUAL:
                return x >= y;

            case LESS_EQUAL:
                return x <= y;

            case PLUS:
                if (useDouble)
                    return x + y;
                return a.intValue() + b.intValue();

            case MINUS:
                if (useDouble)
                    return x - y;
                return a.intValue() - b.intValue();

            case MULTIPLY:
                if (useDouble)
                    return x * y;
                return a.intValue() * b.intValue();

            case DIVIDE:
                if (y == 0) {
                    throw runtimeError(operator, "Division by zero.");
                }
                if (useDouble)
                    return x / y;
                return a.intValue() / b.intValue();

            case MODULO:
                if (y == 0) {
                    throw runtimeError(operator, "Modulo by zero.");
                }
                if (useDouble)
                    return x % y;
                return a.intValue() % b.intValue();

            case POWER:
                double result = Math.pow(x, y);

                if (!useDouble && result == Math.rint(result)
                        && result >= Integer.MIN_VALUE
                        && result <= Integer.MAX_VALUE) {
                    return (int) result;
                }

                return result;

            default:
                throw runtimeError(operator, "Unknown binary operator.");
        }
    }

    // Display runtime errors with line numbers
    private RuntimeException runtimeError(Token token, String message) {

        return new RuntimeException(
                "[Runtime Error] Line " + token.line + ": " + message);
    }

}
