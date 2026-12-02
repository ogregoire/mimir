package be.imgn.mimir.sql.parse;

/** The kinds of token the lexer produces. */
enum TokenKind {
    EOF,
    /** An unquoted identifier or a keyword; see {@link Lexer#keyword()}. */
    WORD,
    QUOTED_IDENTIFIER,
    INTEGER,
    DECIMAL,
    STRING,
    /** A numbered parameter such as {@code $1}. */
    PARAM,
    /** A positional parameter {@code ?}. */
    QUESTION,
    LPAREN,
    RPAREN,
    COMMA,
    SEMICOLON,
    DOT,
    STAR,
    PLUS,
    MINUS,
    SLASH,
    PERCENT,
    EQ,
    NE,
    LT,
    LE,
    GT,
    GE,
    CONCAT,
    DOUBLE_COLON
}
