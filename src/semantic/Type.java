package semantic;

import lexer.Token;

import java.util.Objects;

// The data type of a value, variable or expression as the semantic analyzer sees it
public final class Type {

    public enum Kind { INT, FLOAT, BOOL, STRING, VOID, CACHE, OBJECT, ERROR }

    public static final Type INT = new Type(Kind.INT, null);
    public static final Type FLOAT = new Type(Kind.FLOAT, null);
    public static final Type BOOL = new Type(Kind.BOOL, null);
    public static final Type STRING = new Type(Kind.STRING, null);
    public static final Type VOID = new Type(Kind.VOID, null);
    public static final Type CACHE = new Type(Kind.CACHE, null);
    // The type of an expression that already produced an error; it matches everything,
    // so one mistake does not cause a chain of follow-up "type mismatch" errors
    public static final Type ERROR = new Type(Kind.ERROR, null);

    public final Kind kind;
    public final String className; // only for OBJECT

    private Type(Kind kind, String className) {
        this.kind = kind;
        this.className = className;
    }

    public static Type object(String className) {
        return new Type(Kind.OBJECT, className);
    }

    // The type named by a type keyword token (int, float, bool, string, cache, void)
    public static Type fromToken(Token token) {
        if (token == null) {
            return VOID;
        }
        return switch (token.type) {
            case INT -> INT;
            case FLOAT -> FLOAT;
            case BOOL -> BOOL;
            case STRING -> STRING;
            case CACHE -> CACHE;
            case VOID -> VOID;
            default -> ERROR;
        };
    }

    public boolean isNumeric() {
        return kind == Kind.INT || kind == Kind.FLOAT;
    }

    public boolean isError() {
        return kind == Kind.ERROR;
    }

    // Values of these types can be read from input and printed
    public boolean isPrimitive() {
        return kind == Kind.INT || kind == Kind.FLOAT || kind == Kind.BOOL || kind == Kind.STRING;
    }

    // Can a value of type 'value' be stored in a slot of this type?
    // Identical types match, and an int may widen to a float (but not the other way).
    public boolean accepts(Type value) {
        if (isError() || value.isError()) {
            return true;
        }
        if (kind == Kind.FLOAT && value.kind == Kind.INT) {
            return true;
        }
        return equals(value);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Type t && t.kind == kind && Objects.equals(t.className, className);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, className);
    }

    @Override
    public String toString() {
        return switch (kind) {
            case OBJECT -> className;
            case ERROR -> "unknown";
            default -> kind.name().toLowerCase();
        };
    }
}
