package be.imgn.mimir.sql.parse;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Splits SQL text into tokens, one at a time and in place.
 *
 * <p>The current token is described by its kind and its start and end offsets; text is only materialised when the
 * parser asks for it.
 */
final class Lexer {

    private static final int ASCII = 128;
    private static final int DECIMAL_RADIX = 10;
    private static final byte OTHER = 0;
    private static final byte LETTER = 1;
    private static final byte DIGIT = 2;
    private static final byte QUOTE = 3;
    private static final byte DOUBLE_QUOTE = 4;
    private static final byte DOLLAR = 5;
    private static final byte[] CLASSES = new byte[ASCII];
    private static final @Nullable TokenKind[] SINGLE = new TokenKind[ASCII];
    private static final String[] DOUBLE = {"<>", "!=", "<=", ">=", "||", "::"};
    private static final TokenKind[] DOUBLE_KINDS = {
        TokenKind.NE, TokenKind.NE, TokenKind.LE, TokenKind.GE, TokenKind.CONCAT, TokenKind.DOUBLE_COLON
    };
    private static final String SINGLE_CHARS = "?(),;.*+-/%=<>";
    private static final TokenKind[] SINGLE_KINDS = {
        TokenKind.QUESTION, TokenKind.LPAREN, TokenKind.RPAREN, TokenKind.COMMA, TokenKind.SEMICOLON,
        TokenKind.DOT, TokenKind.STAR, TokenKind.PLUS, TokenKind.MINUS, TokenKind.SLASH,
        TokenKind.PERCENT, TokenKind.EQ, TokenKind.LT, TokenKind.GT
    };

    private final String sql;
    private int position;
    private TokenKind kind = TokenKind.EOF;
    private @Nullable Keyword keyword;
    private int start;
    private int end;

    static {
        for (char c = 'a'; c <= 'z'; c++) {
            CLASSES[c] = LETTER;
            CLASSES[Character.toUpperCase(c)] = LETTER;
        }
        for (char c = '0'; c <= '9'; c++) {
            CLASSES[c] = DIGIT;
        }
        CLASSES['_'] = LETTER;
        CLASSES['\''] = QUOTE;
        CLASSES['"'] = DOUBLE_QUOTE;
        CLASSES['$'] = DOLLAR;
        for (int i = 0; i < SINGLE_CHARS.length(); i++) {
            SINGLE[SINGLE_CHARS.charAt(i)] = SINGLE_KINDS[i];
        }
    }

    Lexer(String sql) {
        this.sql = sql;
        advance();
    }

    TokenKind kind() {
        return kind;
    }

    /** The keyword spelled by the current token, if it is an unquoted word that is one. */
    @Nullable
    Keyword keyword() {
        return keyword;
    }

    int start() {
        return start;
    }

    /** The SQL text from a token start previously obtained from {@link #start()} up to the current token. */
    String textSince(int from) {
        return sql.substring(from, start).strip();
    }

    /** Re-positions the lexer on a token start previously obtained from {@link #start()}. */
    void reset(int tokenStart) {
        position = tokenStart;
        advance();
    }

    /** The source text of the current token. */
    String raw() {
        return sql.substring(start, end);
    }

    /** The current word or quoted identifier as an identifier: folded to lower case unless quoted. */
    String identifier() {
        if (kind == TokenKind.QUOTED_IDENTIFIER) {
            return sql.substring(start + 1, end - 1).replace("\"\"", "\"");
        }
        return raw().toLowerCase(Locale.ROOT);
    }

    /** The value of the current string literal. */
    String string() {
        return sql.substring(start + 1, end - 1).replace("''", "'");
    }

    /** The number of the current {@code $n} parameter. */
    int parameter() {
        return Integer.parseInt(sql, start + 1, end, DECIMAL_RADIX);
    }

    void advance() {
        skipTrivia();
        start = position;
        keyword = null;
        if (position >= sql.length()) {
            kind = TokenKind.EOF;
        } else {
            scan(sql.charAt(position));
        }
        end = position;
    }

    MimirException error() {
        if (kind == TokenKind.EOF) {
            return new MimirException(SqlState.SYNTAX_ERROR, "syntax error at end of input");
        }
        return new MimirException(
                SqlState.SYNTAX_ERROR, "syntax error at or near \"" + raw() + "\" (position " + (start + 1) + ")");
    }

    private void scan(char c) {
        byte type = classOf(c);
        if (type == LETTER) {
            word();
        } else if (type == DIGIT || (c == '.' && isDigit(position + 1))) {
            number();
        } else if (type == QUOTE) {
            quoted('\'', TokenKind.STRING);
        } else if (type == DOUBLE_QUOTE) {
            quoted('"', TokenKind.QUOTED_IDENTIFIER);
        } else if (type == DOLLAR) {
            parameterToken();
        } else {
            operator(c);
        }
    }

    private void word() {
        int i = position + 1;
        while (i < sql.length() && isWordPart(sql.charAt(i))) {
            i++;
        }
        kind = TokenKind.WORD;
        keyword = Keyword.find(sql, position, i);
        position = i;
    }

    private void number() {
        int i = digits(position);
        kind = TokenKind.INTEGER;
        if (i < sql.length() && sql.charAt(i) == '.') {
            i = digits(i + 1);
            kind = TokenKind.DECIMAL;
        }
        if (i < sql.length() && (sql.charAt(i) | ' ') == 'e') {
            int exponent = i + 1;
            if (exponent < sql.length() && (sql.charAt(exponent) == '+' || sql.charAt(exponent) == '-')) {
                exponent++;
            }
            if (isDigit(exponent)) {
                i = digits(exponent);
                kind = TokenKind.DECIMAL;
            }
        }
        position = i;
    }

    private int digits(int from) {
        int i = from;
        while (isDigit(i)) {
            i++;
        }
        return i;
    }

    /** Scans a quoted token in which the quote character is escaped by doubling it. */
    private void quoted(char quote, TokenKind result) {
        int i = position + 1;
        while (true) {
            int close = sql.indexOf(quote, i);
            if (close < 0) {
                throw new MimirException(
                        SqlState.SYNTAX_ERROR,
                        "unterminated quoted " + (quote == '"' ? "identifier" : "string") + " (position "
                                + (position + 1) + ")");
            }
            i = close + 1;
            if (i >= sql.length() || sql.charAt(i) != quote) {
                break;
            }
            i++;
        }
        kind = result;
        position = i;
    }

    private void parameterToken() {
        int i = digits(position + 1);
        kind = TokenKind.PARAM;
        position = i;
        if (i == start + 1) {
            end = i;
            throw error();
        }
    }

    private void operator(char c) {
        for (int i = 0; i < DOUBLE.length; i++) {
            if (sql.startsWith(DOUBLE[i], position)) {
                kind = DOUBLE_KINDS[i];
                position += 2;
                return;
            }
        }
        TokenKind single = c < ASCII ? SINGLE[c] : null;
        position++;
        if (single == null) {
            kind = TokenKind.EOF;
            end = position;
            throw new MimirException(
                    SqlState.SYNTAX_ERROR, "unexpected character \"" + c + "\" (position " + position + ")");
        }
        kind = single;
    }

    private void skipTrivia() {
        while (position < sql.length()) {
            char c = sql.charAt(position);
            if (Character.isWhitespace(c)) {
                position++;
            } else if (sql.startsWith("--", position)) {
                int newline = sql.indexOf('\n', position);
                position = newline < 0 ? sql.length() : newline + 1;
            } else if (sql.startsWith("/*", position)) {
                blockComment();
            } else {
                return;
            }
        }
    }

    private void blockComment() {
        int open = position;
        int depth = 0;
        do {
            if (sql.startsWith("/*", position)) {
                depth++;
                position += 2;
            } else if (sql.startsWith("*/", position)) {
                depth--;
                position += 2;
            } else {
                position++;
            }
        } while (depth > 0 && position < sql.length());
        if (depth > 0) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "unterminated comment (position " + (open + 1) + ")");
        }
    }

    private boolean isDigit(int index) {
        return index < sql.length() && classOf(sql.charAt(index)) == DIGIT;
    }

    private static boolean isWordPart(char c) {
        byte type = classOf(c);
        return type == LETTER || type == DIGIT || type == DOLLAR;
    }

    private static byte classOf(char c) {
        if (c < ASCII) {
            return CLASSES[c];
        }
        return Character.isLetter(c) ? LETTER : OTHER;
    }
}
