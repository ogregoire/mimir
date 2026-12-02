package be.imgn.mimir.type;

/**
 * A SQL data type with its modifiers.
 *
 * @param kind the type family
 * @param precision the maximum length of a {@code VARCHAR}, the precision of a {@code NUMERIC}, or {@link #UNLIMITED}
 * @param scale the scale of a {@code NUMERIC}, otherwise zero
 */
public record DataType(TypeKind kind, int precision, int scale) {

    /** The precision of a type declared without one. */
    public static final int UNLIMITED = -1;

    /**
     * Returns the type of a kind without modifiers.
     *
     * @param kind the type family
     * @return the type
     */
    public static DataType of(TypeKind kind) {
        return new DataType(kind, UNLIMITED, 0);
    }

    @Override
    public String toString() {
        if (precision == UNLIMITED) {
            return kind.name();
        }
        return scale == 0 ? kind + "(" + precision + ")" : kind + "(" + precision + "," + scale + ")";
    }
}
