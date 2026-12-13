package semantic;

import lexer.Token;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

// One entry in the symbol table: a variable, parameter, field, function, method, class or object
public class Symbol {

    public enum Kind { VARIABLE, PARAMETER, FIELD, FUNCTION, METHOD, CLASS, OBJECT }

    public final String name;
    public final Kind kind;
    public final Type type;          // variable/field/object type, or a function's return type
    public final String scope;       // where it was declared, e.g. "global", "main", "Enemy"
    public final Token declaredAt;

    // limit (min, max) of a clamped int/float variable or field; null when not clamped
    public Double min;
    public Double max;

    // Value known at analysis time (Integer, Double, Boolean, String) or a Value.Unknown
    public Object value = Value.unknown("no value yet");
    public boolean used;
    public boolean hasValue;         // set by an initializer, assignment, read or increment
    public int destroyedOnLine;      // objects only; 0 while the object exists

    // Functions and methods
    public final List<Type> parameterTypes = new ArrayList<>();
    public boolean untyped;          // 'func main()' with no return type
    public boolean called;
    public final Set<String> writesGlobals = new LinkedHashSet<>(); // globals it assigns
    public final Set<String> writesFields = new LinkedHashSet<>();  // fields of its object it assigns

    // Classes: their members
    public final Map<String, Symbol> fields = new LinkedHashMap<>();
    public final Map<String, Symbol> methods = new LinkedHashMap<>();

    // Objects: the current value of each field of this instance
    public final Map<String, Object> fieldValues = new LinkedHashMap<>();

    // snapshot() saves here and undo() restores from it
    public Object snapshotValue;
    public Map<String, Object> snapshotFields;
    public String snapshotLabel;

    public Symbol(String name, Kind kind, Type type, String scope, Token declaredAt) {
        this.name = name;
        this.kind = kind;
        this.type = type;
        this.scope = scope;
        this.declaredAt = declaredAt;
    }

    public boolean isClamped() {
        return min != null && max != null;
    }

    public String limitText() {
        return isClamped() ? "(" + Value.number(min) + ", " + Value.number(max) + ")" : "";
    }

    public boolean isValueHolder() {
        return kind == Kind.VARIABLE || kind == Kind.PARAMETER || kind == Kind.FIELD;
    }

    // What the Value column of the symbol table shows
    public String valueText() {
        return switch (kind) {
            case FUNCTION, METHOD -> "(" + String.join(", ", parameterTypes.stream().map(Type::toString).toList())
                + ") -> " + (untyped ? "any" : type.toString());
            case CLASS -> fields.size() + " field(s), " + methods.size() + " method(s)";
            case OBJECT -> {
                if (destroyedOnLine > 0) {
                    yield "destroyed (line " + destroyedOnLine + ")";
                }
                List<String> parts = new ArrayList<>();
                fieldValues.forEach((field, v) -> parts.add(field + "=" + Value.show(v)));
                yield "{" + String.join(", ", parts) + "}";
            }
            default -> Value.show(value);
        };
    }

    public String kindText() {
        return kind.name().toLowerCase();
    }
}
