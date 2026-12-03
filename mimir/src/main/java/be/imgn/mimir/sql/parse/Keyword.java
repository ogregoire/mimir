package be.imgn.mimir.sql.parse;

import org.jspecify.annotations.Nullable;

/** SQL keywords. Reserved ones cannot be used as identifiers without quoting. */
enum Keyword {
    ALL(true),
    ALTER(false),
    ALWAYS(false),
    AND(true),
    AS(true),
    ASC(true),
    BEGIN(false),
    BETWEEN(true),
    BY(false),
    CASE(true),
    CAST(true),
    CHECK(true),
    COMMIT(false),
    COMMITTED(false),
    CONFLICT(false),
    CONSTRAINT(true),
    CREATE(true),
    CROSS(true),
    DEFAULT(true),
    DELETE(false),
    DESC(true),
    DISTINCT(true),
    DO(true),
    DROP(false),
    ELSE(true),
    END(true),
    EXCEPT(true),
    EXISTS(true),
    EXPLAIN(false),
    FALSE(true),
    FIRST(false),
    FOREIGN(true),
    FROM(true),
    FULL(true),
    GENERATED(false),
    GROUP(true),
    HAVING(true),
    IDENTITY(false),
    IF(false),
    ILIKE(true),
    IN(true),
    INDEX(false),
    INNER(true),
    INSERT(false),
    INTERSECT(true),
    INTO(true),
    IS(true),
    ISNULL(true),
    ISOLATION(false),
    JOIN(true),
    KEY(false),
    LAST(false),
    LEFT(true),
    LEVEL(false),
    LIKE(true),
    LIMIT(true),
    NOT(true),
    NOTHING(false),
    NOTNULL(true),
    NULL(true),
    NULLS(false),
    OFFSET(true),
    ON(true),
    OR(true),
    ORDER(true),
    OUTER(true),
    PRIMARY(true),
    READ(false),
    REFERENCES(true),
    RELEASE(false),
    REPEATABLE(false),
    RESET(false),
    RETURNING(true),
    RIGHT(true),
    ROLLBACK(false),
    SAVEPOINT(false),
    SELECT(true),
    SERIALIZABLE(false),
    SET(false),
    SHOW(false),
    START(false),
    TABLE(true),
    THEN(true),
    TO(true),
    TRANSACTION(false),
    TRUE(true),
    TRUNCATE(false),
    UNCOMMITTED(false),
    UNION(true),
    UNIQUE(true),
    UPDATE(false),
    USING(true),
    VACUUM(false),
    VALUES(false),
    WHEN(true),
    WHERE(true),
    WITH(true),
    WORK(false);

    private static final int LOOKUP_SIZE = 512;
    private static final int HASH_FACTOR = 31;
    private static final int UPPER_CASE_MASK = 0xDF;
    private static final @Nullable Keyword[] LOOKUP = new Keyword[LOOKUP_SIZE];

    private final boolean reserved;

    static {
        for (Keyword keyword : values()) {
            String name = keyword.name();
            int slot = hash(name, 0, name.length());
            while (LOOKUP[slot] != null) {
                slot = (slot + 1) & (LOOKUP_SIZE - 1);
            }
            LOOKUP[slot] = keyword;
        }
    }

    Keyword(boolean reserved) {
        this.reserved = reserved;
    }

    boolean reserved() {
        return reserved;
    }

    /** Finds the keyword spelled, in any case, by a region of a string; no allocation. */
    static @Nullable Keyword find(String text, int start, int end) {
        int length = end - start;
        int slot = hash(text, start, end);
        Keyword candidate = LOOKUP[slot];
        while (candidate != null) {
            String name = candidate.name();
            if (name.length() == length && name.regionMatches(true, 0, text, start, length)) {
                return candidate;
            }
            slot = (slot + 1) & (LOOKUP_SIZE - 1);
            candidate = LOOKUP[slot];
        }
        return null;
    }

    private static int hash(String text, int start, int end) {
        int hash = 0;
        for (int i = start; i < end; i++) {
            hash = hash * HASH_FACTOR + (text.charAt(i) & UPPER_CASE_MASK);
        }
        return hash & (LOOKUP_SIZE - 1);
    }
}
