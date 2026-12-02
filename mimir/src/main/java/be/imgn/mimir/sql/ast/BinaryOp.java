package be.imgn.mimir.sql.ast;

/** Binary operators. */
public enum BinaryOp {
    /** Addition. */
    ADD("+"),
    /** Subtraction. */
    SUB("-"),
    /** Multiplication. */
    MUL("*"),
    /** Division. */
    DIV("/"),
    /** Remainder. */
    MOD("%"),
    /** String concatenation. */
    CONCAT("||"),
    /** Equality. */
    EQ("="),
    /** Inequality. */
    NE("<>"),
    /** Less than. */
    LT("<"),
    /** Less than or equal. */
    LE("<="),
    /** Greater than. */
    GT(">"),
    /** Greater than or equal. */
    GE(">="),
    /** Logical conjunction. */
    AND("AND"),
    /** Logical disjunction. */
    OR("OR");

    private final String symbol;

    BinaryOp(String symbol) {
        this.symbol = symbol;
    }

    /**
     * Returns the SQL spelling of the operator.
     *
     * @return the symbol
     */
    public String symbol() {
        return symbol;
    }
}
