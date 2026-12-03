package be.imgn.mimir.sql.parse;

import be.imgn.mimir.DataType;
import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.sql.ast.ReferentialAction;
import be.imgn.mimir.sql.ast.Statement;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Parses statements other than queries: data changes, definitions and transaction control. */
final class StatementParser {

    private static final Map<Keyword, Function<StatementParser, Statement>> STATEMENTS = new EnumMap<>(Keyword.class);
    private static final Map<Keyword, BiConsumer<StatementParser, ColumnBuilder>> COLUMN_CONSTRAINTS =
            new EnumMap<>(Keyword.class);

    private final Tokens tokens;
    private final QueryParser queries;

    static {
        STATEMENTS.put(Keyword.SELECT, p -> p.queries.query());
        STATEMENTS.put(Keyword.VALUES, p -> p.queries.query());
        STATEMENTS.put(Keyword.WITH, p -> p.queries.query());
        STATEMENTS.put(Keyword.INSERT, StatementParser::insert);
        STATEMENTS.put(Keyword.UPDATE, StatementParser::update);
        STATEMENTS.put(Keyword.DELETE, StatementParser::delete);
        STATEMENTS.put(Keyword.TRUNCATE, StatementParser::truncate);
        STATEMENTS.put(Keyword.VACUUM, StatementParser::vacuum);
        STATEMENTS.put(Keyword.CREATE, StatementParser::create);
        STATEMENTS.put(Keyword.DROP, StatementParser::drop);
        STATEMENTS.put(Keyword.ALTER, StatementParser::alter);
        STATEMENTS.put(Keyword.BEGIN, StatementParser::begin);
        STATEMENTS.put(Keyword.START, StatementParser::begin);
        STATEMENTS.put(Keyword.COMMIT, StatementParser::commit);
        STATEMENTS.put(Keyword.END, StatementParser::commit);
        STATEMENTS.put(Keyword.ROLLBACK, StatementParser::rollback);
        STATEMENTS.put(Keyword.SAVEPOINT, p -> new Statement.Savepoint(p.skipThenIdentifier()));
        STATEMENTS.put(Keyword.RELEASE, StatementParser::release);
        STATEMENTS.put(Keyword.SET, StatementParser::set);
        STATEMENTS.put(Keyword.RESET, p -> {
            p.tokens.advance();
            return new Statement.SetOption(p.tokens.identifier(), null);
        });
        STATEMENTS.put(Keyword.SHOW, p -> {
            p.tokens.advance();
            return new Statement.Show(p.tokens.identifier());
        });
        STATEMENTS.put(Keyword.EXPLAIN, p -> new Statement.Explain(p.skipThenStatement()));

        COLUMN_CONSTRAINTS.put(Keyword.NOT, (p, c) -> {
            p.tokens.advance();
            p.tokens.expect(Keyword.NULL);
            c.notNull = true;
        });
        COLUMN_CONSTRAINTS.put(Keyword.NULL, (p, c) -> p.tokens.advance());
        COLUMN_CONSTRAINTS.put(Keyword.PRIMARY, (p, c) -> {
            p.tokens.advance();
            p.tokens.expect(Keyword.KEY);
            c.primaryKey = true;
        });
        COLUMN_CONSTRAINTS.put(Keyword.UNIQUE, (p, c) -> {
            p.tokens.advance();
            c.unique = true;
        });
        COLUMN_CONSTRAINTS.put(Keyword.DEFAULT, (p, c) -> {
            p.tokens.advance();
            int start = p.tokens.mark();
            c.defaultValue = p.queries.expr();
            c.defaultText = p.tokens.textSince(start);
        });
        COLUMN_CONSTRAINTS.put(Keyword.CHECK, (p, c) -> {
            p.tokens.advance();
            c.check = p.parenthesisedExpr();
        });
        COLUMN_CONSTRAINTS.put(Keyword.REFERENCES, (p, c) -> {
            p.tokens.advance();
            c.references = p.reference();
        });
        COLUMN_CONSTRAINTS.put(Keyword.GENERATED, (p, c) -> {
            p.generatedAsIdentity();
            c.identity = true;
        });
        COLUMN_CONSTRAINTS.put(Keyword.CONSTRAINT, (p, c) -> {
            p.tokens.advance();
            p.tokens.identifier();
        });
    }

    StatementParser(Tokens tokens) {
        this.tokens = tokens;
        this.queries = new QueryParser(tokens);
    }

    Statement statement() {
        if (tokens.at(TokenKind.LPAREN)) {
            return queries.query();
        }
        Keyword keyword = tokens.keyword();
        Function<StatementParser, Statement> handler = keyword == null ? null : STATEMENTS.get(keyword);
        if (handler == null) {
            throw tokens.error();
        }
        return handler.apply(this);
    }

    private Statement skipThenStatement() {
        tokens.advance();
        return statement();
    }

    private String skipThenIdentifier() {
        tokens.advance();
        return tokens.identifier();
    }

    // ---------------------------------------------------------------- data changes

    private Statement insert() {
        tokens.advance();
        tokens.expect(Keyword.INTO);
        int position = tokens.position();
        QualifiedName table = queries.qualifiedName();
        List<String> columns = List.of();
        if (tokens.at(TokenKind.LPAREN) && !startsParenthesisedQuery()) {
            columns = queries.nameList();
        }
        Query source = insertSource();
        Statement.OnConflict onConflict = tokens.accept(Keyword.ON) ? onConflict() : null;
        return new Statement.Insert(table, columns, source, onConflict, returning(), position);
    }

    private boolean startsParenthesisedQuery() {
        int mark = tokens.mark();
        tokens.advance();
        boolean query = queries.atQuery();
        tokens.reset(mark);
        return query;
    }

    private Query insertSource() {
        if (tokens.accept(Keyword.DEFAULT)) {
            tokens.expect(Keyword.VALUES);
            return new Query(List.of(), new Query.Values(List.of(List.of())), List.of(), null, null);
        }
        return queries.query();
    }

    private Statement.OnConflict onConflict() {
        tokens.expect(Keyword.CONFLICT);
        List<String> columns = tokens.at(TokenKind.LPAREN) ? queries.nameList() : List.of();
        tokens.expect(Keyword.DO);
        if (tokens.accept(Keyword.NOTHING)) {
            return new Statement.OnConflict(columns, List.of(), null);
        }
        tokens.expect(Keyword.UPDATE);
        tokens.expect(Keyword.SET);
        List<Statement.Assignment> updates = assignments();
        Expr where = tokens.accept(Keyword.WHERE) ? queries.expr() : null;
        return new Statement.OnConflict(columns, updates, where);
    }

    private Statement update() {
        tokens.advance();
        int position = tokens.position();
        QualifiedName table = queries.qualifiedName();
        String alias = tokens.at(Keyword.SET) ? null : queries.alias();
        tokens.expect(Keyword.SET);
        List<Statement.Assignment> assignments = assignments();
        Expr where = tokens.accept(Keyword.WHERE) ? queries.expr() : null;
        return new Statement.Update(table, alias, assignments, where, returning(), position);
    }

    private List<Statement.Assignment> assignments() {
        List<Statement.Assignment> assignments = new ArrayList<>();
        do {
            String column = tokens.identifier();
            tokens.expect(TokenKind.EQ);
            assignments.add(new Statement.Assignment(column, queries.expr()));
        } while (tokens.accept(TokenKind.COMMA));
        return assignments;
    }

    private Statement delete() {
        tokens.advance();
        tokens.expect(Keyword.FROM);
        int position = tokens.position();
        QualifiedName table = queries.qualifiedName();
        String alias = queries.alias();
        Expr where = tokens.accept(Keyword.WHERE) ? queries.expr() : null;
        return new Statement.Delete(table, alias, where, returning(), position);
    }

    private List<Query.SelectItem> returning() {
        return tokens.accept(Keyword.RETURNING) ? queries.selectItems() : List.of();
    }

    private Statement truncate() {
        tokens.advance();
        tokens.accept(Keyword.TABLE);
        int position = tokens.position();
        return new Statement.Truncate(queries.qualifiedName(), position);
    }

    private Statement vacuum() {
        tokens.advance();
        boolean all = tokens.at(TokenKind.EOF) || tokens.at(TokenKind.SEMICOLON);
        return new Statement.Vacuum(all ? null : queries.qualifiedName());
    }

    // ---------------------------------------------------------------- definitions

    private Statement create() {
        tokens.advance();
        if (tokens.accept(Keyword.TABLE)) {
            return createTable();
        }
        boolean unique = tokens.accept(Keyword.UNIQUE);
        tokens.expect(Keyword.INDEX);
        return createIndex(unique);
    }

    private boolean ifNotExists() {
        if (!tokens.accept(Keyword.IF)) {
            return false;
        }
        tokens.expect(Keyword.NOT);
        tokens.expect(Keyword.EXISTS);
        return true;
    }

    private boolean ifExists() {
        if (!tokens.accept(Keyword.IF)) {
            return false;
        }
        tokens.expect(Keyword.EXISTS);
        return true;
    }

    private Statement createTable() {
        boolean ifNotExists = ifNotExists();
        int position = tokens.position();
        QualifiedName name = queries.qualifiedName();
        List<Statement.ColumnDef> columns = new ArrayList<>();
        List<Statement.TableConstraint> constraints = new ArrayList<>();
        tokens.expect(TokenKind.LPAREN);
        do {
            if (atTableConstraint()) {
                constraints.add(tableConstraint());
            } else {
                columns.add(columnDef());
            }
        } while (tokens.accept(TokenKind.COMMA));
        tokens.expect(TokenKind.RPAREN);
        return new Statement.CreateTable(name, ifNotExists, columns, constraints, position);
    }

    private boolean atTableConstraint() {
        return tokens.at(Keyword.CONSTRAINT)
                || tokens.at(Keyword.PRIMARY)
                || tokens.at(Keyword.UNIQUE)
                || tokens.at(Keyword.CHECK)
                || tokens.at(Keyword.FOREIGN);
    }

    private Statement.TableConstraint tableConstraint() {
        String name = tokens.accept(Keyword.CONSTRAINT) ? tokens.identifier() : null;
        if (tokens.accept(Keyword.PRIMARY)) {
            tokens.expect(Keyword.KEY);
            return new Statement.PrimaryKey(name, queries.nameList());
        }
        if (tokens.accept(Keyword.UNIQUE)) {
            return new Statement.Unique(name, queries.nameList());
        }
        if (tokens.accept(Keyword.CHECK)) {
            return new Statement.Check(name, parenthesisedExpr());
        }
        tokens.expect(Keyword.FOREIGN);
        tokens.expect(Keyword.KEY);
        List<String> columns = queries.nameList();
        tokens.expect(Keyword.REFERENCES);
        return new Statement.ForeignKey(name, columns, reference());
    }

    private Statement.ColumnDef columnDef() {
        ColumnBuilder column = new ColumnBuilder(tokens.identifier());
        column.identity = tokens.kind() == TokenKind.WORD
                && TypeNames.isSerial(tokens.raw().toLowerCase(Locale.ROOT));
        column.type = queries.type();
        while (true) {
            Keyword keyword = tokens.keyword();
            BiConsumer<StatementParser, ColumnBuilder> handler =
                    keyword == null ? null : COLUMN_CONSTRAINTS.get(keyword);
            if (handler == null) {
                return column.build();
            }
            handler.accept(this, column);
        }
    }

    private void generatedAsIdentity() {
        tokens.advance();
        if (!tokens.accept(Keyword.ALWAYS)) {
            tokens.expect(Keyword.BY);
            tokens.expect(Keyword.DEFAULT);
        }
        tokens.expect(Keyword.AS);
        tokens.expect(Keyword.IDENTITY);
    }

    private Expr parenthesisedExpr() {
        tokens.expect(TokenKind.LPAREN);
        Expr expr = queries.expr();
        tokens.expect(TokenKind.RPAREN);
        return expr;
    }

    private Statement.Reference reference() {
        QualifiedName table = queries.qualifiedName();
        List<String> columns = tokens.at(TokenKind.LPAREN) ? queries.nameList() : List.of();
        ReferentialAction[] actions = {ReferentialAction.NO_ACTION, ReferentialAction.NO_ACTION};
        boolean more = true;
        while (more) {
            if (tokens.accept(Keyword.ON)) {
                boolean delete = tokens.accept(Keyword.DELETE);
                if (!delete) {
                    tokens.expect(Keyword.UPDATE);
                }
                actions[delete ? 0 : 1] = referentialAction();
            } else {
                more = referenceOption();
            }
        }
        return new Statement.Reference(table, columns, actions[0], actions[1]);
    }

    private ReferentialAction referentialAction() {
        ReferentialAction action = ReferentialAction.NO_ACTION;
        if (tokens.accept(Keyword.SET)) {
            action = tokens.accept(Keyword.NULL) ? ReferentialAction.SET_NULL : ReferentialAction.SET_DEFAULT;
            if (action == ReferentialAction.SET_DEFAULT) {
                tokens.expect(Keyword.DEFAULT);
            }
        } else if (tokens.acceptWord("cascade")) {
            action = ReferentialAction.CASCADE;
        } else if (tokens.acceptWord("restrict")) {
            action = ReferentialAction.RESTRICT;
        } else if (!tokens.acceptWord("no") || !tokens.acceptWord("action")) {
            throw tokens.error();
        }
        return action;
    }

    /** Reads an option of a foreign key that changes nothing, if there is one; the others are not supported. */
    private boolean referenceOption() {
        int start = tokens.mark();
        boolean read = false;
        if (tokens.acceptWord("match")) {
            read = tokens.acceptWord("simple") || unsupported("MATCH FULL and MATCH PARTIAL");
        } else if (tokens.acceptWord("deferrable")) {
            read = unsupported("deferrable constraints");
        } else if (tokens.acceptWord("initially")) {
            read = tokens.acceptWord("immediate") || unsupported("deferrable constraints");
        } else {
            read = tokens.accept(Keyword.NOT) && tokens.acceptWord("deferrable");
        }
        if (!read) {
            tokens.reset(start);
        }
        return read;
    }

    private static boolean unsupported(String feature) {
        throw new MimirException(SqlState.FEATURE_NOT_SUPPORTED, feature + " are not supported");
    }

    private Statement createIndex(boolean unique) {
        boolean ifNotExists = ifNotExists();
        int position = tokens.position();
        String name = tokens.at(Keyword.ON) ? null : tokens.identifier();
        tokens.expect(Keyword.ON);
        QualifiedName table = queries.qualifiedName();
        List<Statement.IndexColumn> columns = new ArrayList<>();
        tokens.expect(TokenKind.LPAREN);
        do {
            String column = tokens.identifier();
            boolean descending = tokens.accept(Keyword.DESC);
            if (!descending) {
                tokens.accept(Keyword.ASC);
            }
            columns.add(new Statement.IndexColumn(column, descending));
        } while (tokens.accept(TokenKind.COMMA));
        tokens.expect(TokenKind.RPAREN);
        return new Statement.CreateIndex(name, table, columns, unique, ifNotExists, position);
    }

    private Statement drop() {
        tokens.advance();
        if (tokens.accept(Keyword.INDEX)) {
            boolean ifExists = ifExists();
            int position = tokens.position();
            return new Statement.DropIndex(queries.qualifiedName(), ifExists, position);
        }
        tokens.expect(Keyword.TABLE);
        boolean ifExists = ifExists();
        int position = tokens.position();
        List<QualifiedName> names = new ArrayList<>();
        do {
            names.add(queries.qualifiedName());
        } while (tokens.accept(TokenKind.COMMA));
        return new Statement.DropTable(names, ifExists, position);
    }

    private Statement alter() {
        tokens.advance();
        tokens.expect(Keyword.TABLE);
        boolean ifExists = ifExists();
        int position = tokens.position();
        QualifiedName name = queries.qualifiedName();
        List<Statement.AlterAction> actions = new ArrayList<>();
        do {
            actions.add(alterAction());
        } while (tokens.accept(TokenKind.COMMA));
        return new Statement.AlterTable(name, ifExists, actions, position);
    }

    private Statement.AlterAction alterAction() {
        if (tokens.acceptWord("add")) {
            return add();
        }
        if (tokens.accept(Keyword.DROP)) {
            return dropPart();
        }
        if (tokens.acceptWord("rename")) {
            return rename();
        }
        tokens.expect(Keyword.ALTER);
        tokens.acceptWord("column");
        String column = tokens.identifier();
        return tokens.accept(Keyword.DROP) ? dropColumnRule(column) : setColumnRule(column);
    }

    private Statement.AlterAction add() {
        if (atTableConstraint()) {
            return new Statement.AddConstraint(tableConstraint());
        }
        tokens.acceptWord("column");
        boolean ifNotExists = ifNotExists();
        return new Statement.AddColumn(columnDef(), ifNotExists);
    }

    private Statement.AlterAction dropPart() {
        boolean constraint = tokens.accept(Keyword.CONSTRAINT);
        if (!constraint) {
            tokens.acceptWord("column");
        }
        boolean ifExists = ifExists();
        String name = tokens.identifier();
        boolean cascade = tokens.acceptWord("cascade");
        if (!cascade) {
            tokens.acceptWord("restrict");
        }
        return constraint
                ? new Statement.DropConstraint(name, ifExists, cascade)
                : new Statement.DropColumn(name, ifExists, cascade);
    }

    private Statement.AlterAction rename() {
        if (tokens.accept(Keyword.TO)) {
            return new Statement.RenameTable(tokens.identifier());
        }
        boolean constraint = tokens.accept(Keyword.CONSTRAINT);
        if (!constraint) {
            tokens.acceptWord("column");
        }
        String from = tokens.identifier();
        tokens.expect(Keyword.TO);
        String to = tokens.identifier();
        return constraint ? new Statement.RenameConstraint(from, to) : new Statement.RenameColumn(from, to);
    }

    private Statement.AlterAction dropColumnRule(String column) {
        if (tokens.accept(Keyword.DEFAULT)) {
            return new Statement.SetDefault(column, null, null);
        }
        tokens.expect(Keyword.NOT);
        tokens.expect(Keyword.NULL);
        return new Statement.SetNotNull(column, false);
    }

    private Statement.AlterAction setColumnRule(String column) {
        boolean set = tokens.accept(Keyword.SET);
        if (set && tokens.accept(Keyword.DEFAULT)) {
            int start = tokens.mark();
            Expr value = queries.expr();
            return new Statement.SetDefault(column, value, tokens.textSince(start));
        }
        if (set && tokens.accept(Keyword.NOT)) {
            tokens.expect(Keyword.NULL);
            return new Statement.SetNotNull(column, true);
        }
        if ((set && !tokens.acceptWord("data")) || !tokens.acceptWord("type")) {
            throw tokens.error();
        }
        DataType type = queries.type();
        Expr using = tokens.accept(Keyword.USING) ? queries.expr() : null;
        return new Statement.AlterType(column, type, using);
    }

    // ---------------------------------------------------------------- transactions

    private Statement begin() {
        if (tokens.accept(Keyword.START)) {
            tokens.expect(Keyword.TRANSACTION);
        } else {
            tokens.advance();
            skipWork();
        }
        if (!tokens.accept(Keyword.ISOLATION)) {
            return new Statement.Begin(null);
        }
        tokens.expect(Keyword.LEVEL);
        return new Statement.Begin(isolation());
    }

    private Statement set() {
        tokens.advance();
        if (tokens.accept(Keyword.TRANSACTION)) {
            tokens.expect(Keyword.ISOLATION);
            tokens.expect(Keyword.LEVEL);
            return new Statement.SetTransaction(isolation());
        }
        String name = tokens.identifier();
        if (!tokens.accept(Keyword.TO)) {
            tokens.expect(TokenKind.EQ);
        }
        if (tokens.accept(Keyword.DEFAULT)) {
            return new Statement.SetOption(name, null);
        }
        if (tokens.at(TokenKind.STRING)) {
            return new Statement.SetOption(name, tokens.string());
        }
        if (!tokens.at(TokenKind.INTEGER)) {
            throw tokens.error();
        }
        String value = tokens.raw();
        tokens.advance();
        return new Statement.SetOption(name, value);
    }

    private Statement.Isolation isolation() {
        if (tokens.accept(Keyword.SERIALIZABLE)) {
            return Statement.Isolation.SERIALIZABLE;
        }
        if (tokens.accept(Keyword.REPEATABLE)) {
            tokens.expect(Keyword.READ);
            return Statement.Isolation.REPEATABLE_READ;
        }
        tokens.expect(Keyword.READ);
        if (!tokens.accept(Keyword.UNCOMMITTED)) {
            tokens.expect(Keyword.COMMITTED);
        }
        return Statement.Isolation.READ_COMMITTED;
    }

    private void skipWork() {
        if (!tokens.accept(Keyword.WORK)) {
            tokens.accept(Keyword.TRANSACTION);
        }
    }

    private Statement commit() {
        tokens.advance();
        skipWork();
        return new Statement.Commit();
    }

    private Statement rollback() {
        tokens.advance();
        skipWork();
        if (!tokens.accept(Keyword.TO)) {
            return new Statement.Rollback(null);
        }
        tokens.accept(Keyword.SAVEPOINT);
        return new Statement.Rollback(tokens.identifier());
    }

    private Statement release() {
        tokens.advance();
        tokens.accept(Keyword.SAVEPOINT);
        return new Statement.Release(tokens.identifier());
    }

    /** Collects the parts of a column definition as its constraints are read. */
    private static final class ColumnBuilder {
        private final String name;
        private @Nullable DataType type;
        private boolean notNull;
        private boolean primaryKey;
        private boolean unique;
        private boolean identity;
        private @Nullable Expr defaultValue;
        private @Nullable String defaultText;
        private @Nullable Expr check;
        private Statement.@Nullable Reference references;

        ColumnBuilder(String name) {
            this.name = name;
        }

        Statement.ColumnDef build() {
            DataType columnType = Objects.requireNonNull(type);
            return new Statement.ColumnDef(
                    name,
                    columnType,
                    notNull,
                    primaryKey,
                    unique,
                    identity,
                    defaultValue,
                    defaultText,
                    check,
                    references);
        }
    }
}
