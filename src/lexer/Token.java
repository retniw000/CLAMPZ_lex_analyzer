package lexer;

public class Token {

    public final TokenType type;
    public final String lexeme;
    public final int line;
    // Column of the token's first character, counted from 1
    public final int column;
    // Why the lexeme was rejected; null unless type is INVALID
    public final String error;
    // Extra note for the symbol table (e.g. "Shorthand of 'persist'"); may be null
    public final String remarks;

    public Token(TokenType type, String lexeme, int line) {
        this(type, lexeme, line, 1, null, null);
    }

    public Token(TokenType type, String lexeme, int line, String error) {
        this(type, lexeme, line, 1, error, null);
    }

    public Token(TokenType type, String lexeme, int line, String error, String remarks) {
        this(type, lexeme, line, 1, error, remarks);
    }

    public Token(TokenType type, String lexeme, int line, int column, String error, String remarks) {
        this.type = type;
        this.lexeme = lexeme;
        this.line = line;
        this.column = column;
        this.error = error;
        this.remarks = remarks;
    }

    @Override
    public String toString() {
        return type + " : " + lexeme + " (Line " + line + ")";
    }
}
