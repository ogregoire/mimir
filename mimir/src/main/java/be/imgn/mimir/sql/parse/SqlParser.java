package be.imgn.mimir.sql.parse;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.sql.ast.Statement;
import java.util.ArrayList;
import java.util.List;

/** Entry point of the SQL parser. */
public final class SqlParser {

    private SqlParser() {}

    /**
     * Parses exactly one statement, optionally followed by semicolons.
     *
     * @param sql the SQL text
     * @return the statement
     * @throws MimirException with SQLSTATE 42601 if the text is not one valid statement
     */
    public static Statement parse(String sql) {
        return parseOne(sql).statement();
    }

    /**
     * Parses exactly one statement, optionally followed by semicolons, and counts its parameters.
     *
     * @param sql the SQL text
     * @return the statement and the number of parameters it takes
     * @throws MimirException with SQLSTATE 42601 if the text is not one valid statement
     */
    public static Parsed parseOne(String sql) {
        Tokens tokens = new Tokens(sql);
        Statement statement = new StatementParser(tokens).statement();
        skipSemicolons(tokens);
        if (!tokens.at(TokenKind.EOF)) {
            throw tokens.error();
        }
        return new Parsed(statement, tokens.parameters());
    }

    /**
     * Parses a script of statements separated by semicolons.
     *
     * @param sql the SQL text
     * @return the statements, in order; empty if the text holds none
     * @throws MimirException with SQLSTATE 42601 if the text is not valid
     */
    public static List<Statement> parseScript(String sql) {
        Tokens tokens = new Tokens(sql);
        StatementParser parser = new StatementParser(tokens);
        List<Statement> statements = new ArrayList<>();
        skipSemicolons(tokens);
        while (!tokens.at(TokenKind.EOF)) {
            statements.add(parser.statement());
            if (!tokens.at(TokenKind.EOF)) {
                tokens.expect(TokenKind.SEMICOLON);
            }
            skipSemicolons(tokens);
        }
        return statements;
    }

    private static void skipSemicolons(Tokens tokens) {
        boolean more = true;
        while (more) {
            more = tokens.accept(TokenKind.SEMICOLON);
        }
    }

    /**
     * A parsed statement.
     *
     * @param statement the statement
     * @param parameterCount the highest parameter index it uses, zero if it has no parameters
     */
    public record Parsed(Statement statement, int parameterCount) {}
}
