package semantic;

// Compile-time values: what the analyzer knows about a variable's contents.
// Known values are Integer, Double, Boolean or String; anything only known
// when the program runs (input, loop results, ...) is an Unknown with a reason.
public final class Value {

    private Value() { }

    public record Unknown(String reason) { }

    public static Unknown unknown(String reason) {
        return new Unknown(reason);
    }

    public static boolean known(Object value) {
        return value != null && !(value instanceof Unknown);
    }

    // How a value appears in the symbol table and the change log
    public static String show(Object value) {
        if (value instanceof Unknown u) {
            return "? (" + u.reason() + ")";
        }
        if (value instanceof String s) {
            return "\"" + s + "\"";
        }
        return String.valueOf(value);
    }

    // Like show(), but an unknown value is just "?"
    public static String showShort(Object value) {
        return value instanceof Unknown ? "?" : show(value);
    }

    // 5.0 -> "5", 2.5 -> "2.5"
    public static String number(double d) {
        return d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d);
    }

    // Keep a known number inside a variable's limit; ints stay ints
    public static Object clamp(Object value, Symbol slot) {
        if (!slot.isClamped() || !(value instanceof Number n)) {
            return value;
        }
        double d = Math.max(slot.min, Math.min(slot.max, n.doubleValue()));
        if (d == n.doubleValue()) {
            return value;
        }
        return slot.type.kind == Type.Kind.INT ? (Object) (int) d : (Object) d;
    }

    // Converts a known value to the slot's type, as storing it would (int 3 in a float becomes 3.0)
    public static Object coerce(Object value, Type type) {
        if (type.kind == Type.Kind.FLOAT && value instanceof Integer i) {
            return i.doubleValue();
        }
        return value;
    }
}
