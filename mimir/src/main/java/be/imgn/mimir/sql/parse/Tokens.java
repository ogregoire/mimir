package be.imgn.mimir.sql.parse;

import be.imgn.mimir.MimirException;
import org.jspecify.annotations.Nullable;

/** The token-level vocabulary shared by the parsers: test, accept, expect. */
final class Tokens {

    private final Lexer lexer;
    private int questionMarks;

    Tokens(String sql) {
        this.lexer = new Lexer(sql);
    }

    TokenKind kind() {
        return lexer.kind();
    }

    @Nullable
    Keyword keyword() {
        return lexer.keyword();
    }

    /** The one-based position of the current token in the SQL text. */
    int position() {
        return lexer.start() + 1;
    }

    int mark() {
        return lexer.start();
    }

    void reset(int mark) {
        lexer.reset(mark);
    }

    void advance() {
        lexer.advance();
    }

    String raw() {
        return lexer.raw();
    }

    MimirException error() {
        return lexer.error();
    }

    boolean at(TokenKind kind) {
        return lexer.kind() == kind;
    }

    boolean at(Keyword keyword) {
        return lexer.keyword() == keyword;
    }

    boolean accept(TokenKind kind) {
        if (lexer.kind() != kind) {
            return false;
        }
        lexer.advance();
        return true;
    }

    boolean accept(Keyword keyword) {
        if (lexer.keyword() != keyword) {
            return false;
        }
        lexer.advance();
        return true;
    }

    void expect(TokenKind kind) {
        if (!accept(kind)) {
            throw lexer.error();
        }
    }

    void expect(Keyword keyword) {
        if (!accept(keyword)) {
            throw lexer.error();
        }
    }

    /** Whether the current token can be used as an identifier. */
    boolean atIdentifier() {
        Keyword keyword = lexer.keyword();
        return lexer.kind() == TokenKind.QUOTED_IDENTIFIER
                || (lexer.kind() == TokenKind.WORD && (keyword == null || !keyword.reserved()));
    }

    /** Consumes an identifier: a quoted one or a word that is not a reserved keyword. */
    String identifier() {
        if (!atIdentifier()) {
            throw lexer.error();
        }
        return label();
    }

    /** Consumes any word, reserved or not, as a name: allowed where no keyword can follow. */
    String label() {
        if (lexer.kind() != TokenKind.WORD && lexer.kind() != TokenKind.QUOTED_IDENTIFIER) {
            throw lexer.error();
        }
        String name = lexer.identifier();
        lexer.advance();
        return name;
    }

    /** Consumes an unquoted word if it spells the given lower-case text. */
    boolean acceptWord(String word) {
        if (lexer.kind() != TokenKind.WORD || !lexer.raw().equalsIgnoreCase(word)) {
            return false;
        }
        lexer.advance();
        return true;
    }

    String string() {
        String value = lexer.string();
        lexer.advance();
        return value;
    }

    /** Consumes a parameter token and returns its one-based index. */
    int parameter() {
        int index = lexer.kind() == TokenKind.QUESTION ? ++questionMarks : lexer.parameter();
        lexer.advance();
        return index;
    }
}
