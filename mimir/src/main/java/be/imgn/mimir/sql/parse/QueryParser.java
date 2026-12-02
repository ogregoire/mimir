package be.imgn.mimir.sql.parse;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.sql.ast.BinaryOp;
import be.imgn.mimir.sql.ast.Expr;
import be.imgn.mimir.sql.ast.QualifiedName;
import be.imgn.mimir.sql.ast.Query;
import be.imgn.mimir.type.DataType;
import be.imgn.mimir.type.TypeKind;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * Parses expressions with precedence climbing and queries with recursive descent.
 *
 * <p>Every token that can start or continue an expression is looked up in a table giving its binding power and its
 * handler, so no method needs a large switch.
 */
final class QueryParser {

    private static final int OR_POWER = 1;
    private static final int AND_POWER = 2;
    private static final int NOT_POWER = 3;
    private static final int IS_POWER = 4;
    private static final int COMPARISON_POWER = 5;
    private static final int RANGE_POWER = 6;
    private static final int CONCAT_POWER = 7;
    private static final int ADDITIVE_POWER = 8;
    private static final int MULTIPLICATIVE_POWER = 9;
    private static final int UNARY_POWER = 10;
    private static final int CAST_POWER = 11;

    private static final Map<TokenKind, Integer> POWERS = new EnumMap<>(TokenKind.class);
    private static final Map<TokenKind, BinaryOp> OPERATORS = new EnumMap<>(TokenKind.class);
    private static final Map<Keyword, Integer> KEYWORD_POWERS = new EnumMap<>(Keyword.class);
    private static final Map<Keyword, Infix> KEYWORD_INFIX = new EnumMap<>(Keyword.class);
    private static final Map<TokenKind, Function<QueryParser, Expr>> PREFIX = new EnumMap<>(TokenKind.class);
    private static final Map<Keyword, Function<QueryParser, Expr>> KEYWORD_PREFIX = new EnumMap<>(Keyword.class);
    private static final Map<Keyword, Query.JoinKind> JOIN_KINDS = new EnumMap<>(Keyword.class);

    private final Tokens tokens;

    static {
        operator(TokenKind.EQ, COMPARISON_POWER, BinaryOp.EQ);
        operator(TokenKind.NE, COMPARISON_POWER, BinaryOp.NE);
        operator(TokenKind.LT, COMPARISON_POWER, BinaryOp.LT);
        operator(TokenKind.LE, COMPARISON_POWER, BinaryOp.LE);
        operator(TokenKind.GT, COMPARISON_POWER, BinaryOp.GT);
        operator(TokenKind.GE, COMPARISON_POWER, BinaryOp.GE);
        operator(TokenKind.CONCAT, CONCAT_POWER, BinaryOp.CONCAT);
        operator(TokenKind.PLUS, ADDITIVE_POWER, BinaryOp.ADD);
        operator(TokenKind.MINUS, ADDITIVE_POWER, BinaryOp.SUB);
        operator(TokenKind.STAR, MULTIPLICATIVE_POWER, BinaryOp.MUL);
        operator(TokenKind.SLASH, MULTIPLICATIVE_POWER, BinaryOp.DIV);
        operator(TokenKind.PERCENT, MULTIPLICATIVE_POWER, BinaryOp.MOD);
        POWERS.put(TokenKind.DOUBLE_COLON, CAST_POWER);

        register(Keyword.OR, OR_POWER, (p, left) -> p.logical(BinaryOp.OR, OR_POWER, left));
        register(Keyword.AND, AND_POWER, (p, left) -> p.logical(BinaryOp.AND, AND_POWER, left));
        register(Keyword.IS, IS_POWER, QueryParser::is);
        register(Keyword.ISNULL, IS_POWER, (p, left) -> p.postfixNull(left, false));
        register(Keyword.NOTNULL, IS_POWER, (p, left) -> p.postfixNull(left, true));
        register(Keyword.NOT, RANGE_POWER, QueryParser::negatedRange);
        register(Keyword.IN, RANGE_POWER, (p, left) -> p.in(left, false));
        register(Keyword.BETWEEN, RANGE_POWER, (p, left) -> p.between(left, false));
        register(Keyword.LIKE, RANGE_POWER, (p, left) -> p.like(left, false, false));
        register(Keyword.ILIKE, RANGE_POWER, (p, left) -> p.like(left, false, true));

        PREFIX.put(TokenKind.INTEGER, QueryParser::integer);
        PREFIX.put(TokenKind.DECIMAL, p -> new Expr.Literal(new BigDecimal(p.consumeRaw())));
        PREFIX.put(TokenKind.STRING, p -> new Expr.Literal(p.tokens.string()));
        PREFIX.put(TokenKind.PARAM, p -> new Expr.Param(p.tokens.parameter()));
        PREFIX.put(TokenKind.QUESTION, p -> new Expr.Param(p.tokens.parameter()));
        PREFIX.put(TokenKind.LPAREN, QueryParser::parenthesised);
        PREFIX.put(TokenKind.MINUS, QueryParser::negative);
        PREFIX.put(TokenKind.PLUS, p -> p.skipThen(UNARY_POWER));
        PREFIX.put(TokenKind.WORD, QueryParser::word);
        PREFIX.put(TokenKind.QUOTED_IDENTIFIER, QueryParser::named);

        KEYWORD_PREFIX.put(Keyword.NOT, p -> new Expr.Not(p.skipThen(NOT_POWER)));
        KEYWORD_PREFIX.put(Keyword.NULL, p -> p.constant(null));
        KEYWORD_PREFIX.put(Keyword.TRUE, p -> p.constant(true));
        KEYWORD_PREFIX.put(Keyword.FALSE, p -> p.constant(false));
        KEYWORD_PREFIX.put(Keyword.CASE, QueryParser::caseExpr);
        KEYWORD_PREFIX.put(Keyword.CAST, QueryParser::cast);
        KEYWORD_PREFIX.put(Keyword.EXISTS, QueryParser::exists);

        JOIN_KINDS.put(Keyword.JOIN, Query.JoinKind.INNER);
        JOIN_KINDS.put(Keyword.INNER, Query.JoinKind.INNER);
        JOIN_KINDS.put(Keyword.LEFT, Query.JoinKind.LEFT);
        JOIN_KINDS.put(Keyword.RIGHT, Query.JoinKind.RIGHT);
        JOIN_KINDS.put(Keyword.FULL, Query.JoinKind.FULL);
        JOIN_KINDS.put(Keyword.CROSS, Query.JoinKind.CROSS);
    }

    QueryParser(Tokens tokens) {
        this.tokens = tokens;
    }

    // ---------------------------------------------------------------- expressions

    Expr expr() {
        return climb(0);
    }

    List<Expr> exprList() {
        List<Expr> list = new ArrayList<>();
        do {
            list.add(expr());
        } while (tokens.accept(TokenKind.COMMA));
        return list;
    }

    DataType type() {
        String name = tokens.identifier();
        TypeKind kind = TypeNames.find(name);
        if (kind == null) {
            throw new MimirException(SqlState.UNDEFINED_OBJECT, "type \"" + name + "\" does not exist");
        }
        if (kind == TypeKind.DOUBLE && "double".equals(name)) {
            if (!tokens.acceptWord("precision")) {
                throw tokens.error();
            }
        } else if ("character".equals(name)) {
            tokens.acceptWord("varying");
        } else if (kind == TypeKind.TIMESTAMP || kind == TypeKind.TIME) {
            kind = timeZoneSuffix(kind);
        }
        return modifiers(kind);
    }

    boolean atQuery() {
        return tokens.at(Keyword.SELECT) || tokens.at(Keyword.VALUES) || tokens.at(Keyword.WITH);
    }

    private Expr climb(int minPower) {
        Function<QueryParser, Expr> prefix = PREFIX.get(tokens.kind());
        if (prefix == null) {
            throw tokens.error();
        }
        Expr left = prefix.apply(this);
        while (true) {
            int power = infixPower();
            if (power <= minPower) {
                return left;
            }
            left = infix(left, power);
        }
    }

    private int infixPower() {
        Keyword keyword = tokens.keyword();
        if (keyword == null) {
            return POWERS.getOrDefault(tokens.kind(), 0);
        }
        if (keyword == Keyword.NOT && !notStartsRange()) {
            return 0;
        }
        return KEYWORD_POWERS.getOrDefault(keyword, 0);
    }

    /** Tells an infix {@code NOT IN/BETWEEN/LIKE} from a {@code NOT} that starts something else. */
    private boolean notStartsRange() {
        int mark = tokens.mark();
        tokens.advance();
        boolean range = tokens.at(Keyword.IN)
                || tokens.at(Keyword.BETWEEN)
                || tokens.at(Keyword.LIKE)
                || tokens.at(Keyword.ILIKE);
        tokens.reset(mark);
        return range;
    }

    private Expr infix(Expr left, int power) {
        Keyword keyword = tokens.keyword();
        if (keyword != null) {
            Infix handler = KEYWORD_INFIX.get(keyword);
            if (handler == null) {
                throw tokens.error();
            }
            return handler.parse(this, left);
        }
        TokenKind kind = tokens.kind();
        tokens.advance();
        BinaryOp op = OPERATORS.get(kind);
        return op == null ? new Expr.Cast(left, type()) : new Expr.Binary(op, left, climb(power));
    }

    private Expr logical(BinaryOp op, int power, Expr left) {
        tokens.advance();
        return new Expr.Binary(op, left, climb(power));
    }

    private Expr is(Expr left) {
        tokens.advance();
        boolean negated = tokens.accept(Keyword.NOT);
        tokens.expect(Keyword.NULL);
        return new Expr.IsNull(left, negated);
    }

    private Expr postfixNull(Expr left, boolean negated) {
        tokens.advance();
        return new Expr.IsNull(left, negated);
    }

    private Expr negatedRange(Expr left) {
        tokens.advance();
        if (tokens.at(Keyword.IN)) {
            return in(left, true);
        }
        if (tokens.at(Keyword.BETWEEN)) {
            return between(left, true);
        }
        return like(left, true, tokens.at(Keyword.ILIKE));
    }

    private Expr in(Expr left, boolean negated) {
        tokens.advance();
        tokens.expect(TokenKind.LPAREN);
        Expr result = atQuery() ? new Expr.InQuery(left, query(), negated) : new Expr.InList(left, exprList(), negated);
        tokens.expect(TokenKind.RPAREN);
        return result;
    }

    private Expr between(Expr left, boolean negated) {
        tokens.advance();
        Expr low = climb(RANGE_POWER);
        tokens.expect(Keyword.AND);
        return new Expr.Between(left, low, climb(RANGE_POWER), negated);
    }

    private Expr like(Expr left, boolean negated, boolean caseInsensitive) {
        tokens.advance();
        return new Expr.Like(left, climb(RANGE_POWER), negated, caseInsensitive);
    }

    private String consumeRaw() {
        String raw = tokens.raw();
        tokens.advance();
        return raw;
    }

    private Expr constant(@Nullable Object value) {
        tokens.advance();
        return new Expr.Literal(value);
    }

    private Expr skipThen(int power) {
        tokens.advance();
        return climb(power);
    }

    private Expr integer() {
        String raw = consumeRaw();
        try {
            return new Expr.Literal(Long.parseLong(raw));
        } catch (NumberFormatException e) {
            return new Expr.Literal(new BigDecimal(raw));
        }
    }

    private Expr negative() {
        Expr operand = skipThen(UNARY_POWER);
        if (operand instanceof Expr.Literal(Long value)) {
            return new Expr.Literal(-value);
        }
        if (operand instanceof Expr.Literal(BigDecimal value)) {
            return new Expr.Literal(value.negate());
        }
        return new Expr.Negate(operand);
    }

    private Expr parenthesised() {
        tokens.advance();
        Expr result = atQuery() ? new Expr.Subquery(query()) : expr();
        tokens.expect(TokenKind.RPAREN);
        return result;
    }

    private Expr word() {
        Keyword keyword = tokens.keyword();
        Function<QueryParser, Expr> handler = keyword == null ? null : KEYWORD_PREFIX.get(keyword);
        return handler == null ? named() : handler.apply(this);
    }

    /** An expression starting with a name: a column, a function call or a typed literal. */
    private Expr named() {
        int position = tokens.position();
        boolean quoted = tokens.at(TokenKind.QUOTED_IDENTIFIER);
        String name = tokens.identifier();
        if (tokens.at(TokenKind.LPAREN)) {
            return call(name, position);
        }
        if (tokens.at(TokenKind.STRING) && !quoted) {
            TypeKind kind = TypeNames.find(name);
            if (kind == null) {
                throw tokens.error();
            }
            return new Expr.Cast(new Expr.Literal(tokens.string()), DataType.of(kind));
        }
        if (tokens.accept(TokenKind.DOT)) {
            return new Expr.Column(name, tokens.label(), position);
        }
        return new Expr.Column(null, name, position);
    }

    private Expr call(String name, int position) {
        tokens.expect(TokenKind.LPAREN);
        if (tokens.accept(TokenKind.STAR)) {
            tokens.expect(TokenKind.RPAREN);
            return new Expr.Call(name, List.of(), false, true, position);
        }
        boolean distinct = tokens.accept(Keyword.DISTINCT);
        List<Expr> args = tokens.at(TokenKind.RPAREN) ? List.of() : exprList();
        tokens.expect(TokenKind.RPAREN);
        return new Expr.Call(name, args, distinct, false, position);
    }

    private Expr caseExpr() {
        tokens.advance();
        Expr operand = tokens.at(Keyword.WHEN) ? null : expr();
        List<Expr.When> whens = new ArrayList<>();
        do {
            tokens.expect(Keyword.WHEN);
            Expr condition = expr();
            tokens.expect(Keyword.THEN);
            whens.add(new Expr.When(condition, expr()));
        } while (tokens.at(Keyword.WHEN));
        Expr otherwise = tokens.accept(Keyword.ELSE) ? expr() : null;
        tokens.expect(Keyword.END);
        return new Expr.Case(operand, whens, otherwise);
    }

    private Expr cast() {
        tokens.advance();
        tokens.expect(TokenKind.LPAREN);
        Expr operand = expr();
        tokens.expect(Keyword.AS);
        DataType type = type();
        tokens.expect(TokenKind.RPAREN);
        return new Expr.Cast(operand, type);
    }

    private Expr exists() {
        tokens.advance();
        tokens.expect(TokenKind.LPAREN);
        Query query = query();
        tokens.expect(TokenKind.RPAREN);
        return new Expr.Exists(query);
    }

    private TypeKind timeZoneSuffix(TypeKind kind) {
        if (tokens.accept(Keyword.WITH)) {
            expectTimeZone();
            return kind == TypeKind.TIMESTAMP ? TypeKind.TIMESTAMPTZ : kind;
        }
        if (tokens.acceptWord("without")) {
            expectTimeZone();
        }
        return kind;
    }

    private void expectTimeZone() {
        if (!tokens.acceptWord("time") || !tokens.acceptWord("zone")) {
            throw tokens.error();
        }
    }

    private DataType modifiers(TypeKind kind) {
        if (!tokens.accept(TokenKind.LPAREN)) {
            return DataType.of(kind);
        }
        int precision = unsignedInt();
        int scale = tokens.accept(TokenKind.COMMA) ? unsignedInt() : 0;
        tokens.expect(TokenKind.RPAREN);
        return new DataType(kind, precision, scale);
    }

    private int unsignedInt() {
        if (!tokens.at(TokenKind.INTEGER)) {
            throw tokens.error();
        }
        try {
            return Integer.parseInt(consumeRaw());
        } catch (NumberFormatException e) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "type modifier is out of range", e);
        }
    }

    // ---------------------------------------------------------------- queries

    Query query() {
        List<Query.Cte> with = tokens.accept(Keyword.WITH) ? ctes() : List.of();
        Query.Body body = body();
        List<Query.OrderItem> orderBy = orderBy();
        Expr limit = null;
        Expr offset = null;
        while (tokens.at(Keyword.LIMIT) || tokens.at(Keyword.OFFSET)) {
            if (tokens.accept(Keyword.LIMIT)) {
                limit = tokens.accept(Keyword.ALL) ? null : expr();
            } else {
                tokens.advance();
                offset = expr();
            }
        }
        return new Query(with, body, orderBy, limit, offset);
    }

    QualifiedName qualifiedName() {
        String first = tokens.identifier();
        if (tokens.accept(TokenKind.DOT)) {
            return new QualifiedName(first, tokens.identifier());
        }
        return new QualifiedName(null, first);
    }

    List<String> nameList() {
        tokens.expect(TokenKind.LPAREN);
        List<String> names = new ArrayList<>();
        do {
            names.add(tokens.identifier());
        } while (tokens.accept(TokenKind.COMMA));
        tokens.expect(TokenKind.RPAREN);
        return names;
    }

    List<Query.SelectItem> selectItems() {
        List<Query.SelectItem> items = new ArrayList<>();
        do {
            items.add(selectItem());
        } while (tokens.accept(TokenKind.COMMA));
        return items;
    }

    @Nullable
    String alias() {
        if (tokens.accept(Keyword.AS)) {
            return tokens.label();
        }
        return tokens.atIdentifier() ? tokens.identifier() : null;
    }

    private List<Query.Cte> ctes() {
        List<Query.Cte> ctes = new ArrayList<>();
        do {
            String name = tokens.identifier();
            List<String> columns = tokens.at(TokenKind.LPAREN) ? nameList() : List.of();
            tokens.expect(Keyword.AS);
            tokens.expect(TokenKind.LPAREN);
            ctes.add(new Query.Cte(name, columns, query()));
            tokens.expect(TokenKind.RPAREN);
        } while (tokens.accept(TokenKind.COMMA));
        return ctes;
    }

    private Query.Body body() {
        Query.Body left = intersections();
        while (tokens.at(Keyword.UNION) || tokens.at(Keyword.EXCEPT)) {
            Query.SetOp op = tokens.accept(Keyword.UNION) ? Query.SetOp.UNION : exceptOp();
            boolean all = setQuantifier();
            left = new Query.SetOperation(op, all, left, intersections());
        }
        return left;
    }

    private Query.SetOp exceptOp() {
        tokens.advance();
        return Query.SetOp.EXCEPT;
    }

    private Query.Body intersections() {
        Query.Body left = primaryBody();
        while (tokens.accept(Keyword.INTERSECT)) {
            boolean all = setQuantifier();
            left = new Query.SetOperation(Query.SetOp.INTERSECT, all, left, primaryBody());
        }
        return left;
    }

    private boolean setQuantifier() {
        if (tokens.accept(Keyword.ALL)) {
            return true;
        }
        tokens.accept(Keyword.DISTINCT);
        return false;
    }

    private Query.Body primaryBody() {
        if (tokens.accept(TokenKind.LPAREN)) {
            Query nested = query();
            tokens.expect(TokenKind.RPAREN);
            return new Query.Nested(nested);
        }
        if (tokens.accept(Keyword.VALUES)) {
            return values();
        }
        tokens.expect(Keyword.SELECT);
        return select();
    }

    private Query.Values values() {
        List<List<Expr>> rows = new ArrayList<>();
        do {
            tokens.expect(TokenKind.LPAREN);
            rows.add(exprList());
            tokens.expect(TokenKind.RPAREN);
        } while (tokens.accept(TokenKind.COMMA));
        return new Query.Values(rows);
    }

    private Query.Select select() {
        boolean distinct = tokens.accept(Keyword.DISTINCT);
        if (!distinct) {
            tokens.accept(Keyword.ALL);
        }
        List<Query.SelectItem> items = selectItems();
        Query.TableRef from = tokens.accept(Keyword.FROM) ? fromList() : null;
        Expr where = tokens.accept(Keyword.WHERE) ? expr() : null;
        List<Expr> groupBy = List.of();
        if (tokens.accept(Keyword.GROUP)) {
            tokens.expect(Keyword.BY);
            groupBy = exprList();
        }
        Expr having = tokens.accept(Keyword.HAVING) ? expr() : null;
        return new Query.Select(distinct, items, from, where, groupBy, having);
    }

    private Query.SelectItem selectItem() {
        if (tokens.accept(TokenKind.STAR)) {
            return new Query.Star(null);
        }
        if (tokens.atIdentifier()) {
            int mark = tokens.mark();
            String qualifier = tokens.identifier();
            if (tokens.accept(TokenKind.DOT) && tokens.accept(TokenKind.STAR)) {
                return new Query.Star(qualifier);
            }
            tokens.reset(mark);
        }
        Expr expr = expr();
        return new Query.Output(expr, alias());
    }

    private Query.TableRef fromList() {
        Query.TableRef left = joined();
        while (tokens.accept(TokenKind.COMMA)) {
            left = new Query.Join(Query.JoinKind.CROSS, left, joined(), null);
        }
        return left;
    }

    private Query.TableRef joined() {
        Query.TableRef left = tablePrimary();
        while (true) {
            Keyword keyword = tokens.keyword();
            Query.JoinKind kind = keyword == null ? null : JOIN_KINDS.get(keyword);
            if (kind == null) {
                return left;
            }
            if (!tokens.accept(Keyword.JOIN)) {
                tokens.advance();
                tokens.accept(Keyword.OUTER);
                tokens.expect(Keyword.JOIN);
            }
            Query.TableRef right = tablePrimary();
            Expr on = null;
            if (kind != Query.JoinKind.CROSS) {
                tokens.expect(Keyword.ON);
                on = expr();
            }
            left = new Query.Join(kind, left, right, on);
        }
    }

    private Query.TableRef tablePrimary() {
        if (!tokens.accept(TokenKind.LPAREN)) {
            int position = tokens.position();
            QualifiedName name = qualifiedName();
            return new Query.Table(name, alias(), position);
        }
        if (!atQuery()) {
            Query.TableRef nested = joined();
            tokens.expect(TokenKind.RPAREN);
            return nested;
        }
        Query query = query();
        tokens.expect(TokenKind.RPAREN);
        String alias = alias();
        if (alias == null) {
            throw new MimirException(SqlState.SYNTAX_ERROR, "subquery in FROM must have an alias");
        }
        return new Query.Derived(query, alias);
    }

    private List<Query.OrderItem> orderBy() {
        if (!tokens.accept(Keyword.ORDER)) {
            return List.of();
        }
        tokens.expect(Keyword.BY);
        List<Query.OrderItem> items = new ArrayList<>();
        do {
            Expr expr = expr();
            boolean descending = tokens.accept(Keyword.DESC);
            if (!descending) {
                tokens.accept(Keyword.ASC);
            }
            Boolean nullsFirst = null;
            if (tokens.accept(Keyword.NULLS)) {
                nullsFirst = tokens.accept(Keyword.FIRST);
                if (!nullsFirst) {
                    tokens.expect(Keyword.LAST);
                }
            }
            items.add(new Query.OrderItem(expr, descending, nullsFirst));
        } while (tokens.accept(TokenKind.COMMA));
        return items;
    }

    private static void operator(TokenKind kind, int power, BinaryOp op) {
        POWERS.put(kind, power);
        OPERATORS.put(kind, op);
    }

    private static void register(Keyword keyword, int power, Infix handler) {
        KEYWORD_POWERS.put(keyword, power);
        KEYWORD_INFIX.put(keyword, handler);
    }

    /** Continues an expression whose left operand is already parsed. */
    @FunctionalInterface
    private interface Infix {
        Expr parse(QueryParser parser, Expr left);
    }
}
