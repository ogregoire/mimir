package be.imgn.mimir.jdbc;

import be.imgn.mimir.StatementKind;
import java.util.Locale;

/**
 * What a transaction-control statement that an application sent as SQL does to the state the connection tracks.
 *
 * <p>The engine tells that a statement is transaction control; which one it is shows in its first words.
 */
enum TransactionControl {
    /** {@code BEGIN} or {@code START TRANSACTION}. */
    BEGIN(false, true, false),
    /** {@code COMMIT}, {@code END} or a full {@code ROLLBACK}. */
    END(false, false, false),
    /** {@code ROLLBACK TO SAVEPOINT}, which also revives a failed transaction. */
    ROLLBACK_TO(true, true, false),
    /** {@code SAVEPOINT}, {@code RELEASE} or {@code SET TRANSACTION}. */
    WITHIN(true, true, true);

    private final boolean needsTransaction;
    private final boolean leavesTransaction;
    private final boolean keepsFailure;

    TransactionControl(boolean needsTransaction, boolean leavesTransaction, boolean keepsFailure) {
        this.needsTransaction = needsTransaction;
        this.leavesTransaction = leavesTransaction;
        this.keepsFailure = keepsFailure;
    }

    /** Classifies a statement the engine reported as transaction control. */
    static TransactionControl of(String sql) {
        String words = leadingWords(sql);
        if (words.startsWith("BEGIN") || words.startsWith("START")) {
            return BEGIN;
        }
        if (words.startsWith("ROLLBACK")) {
            return words.matches("ROLLBACK\\s+(WORK\\s+|TRANSACTION\\s+)?TO\\b.*") ? ROLLBACK_TO : END;
        }
        return words.startsWith("COMMIT") || words.startsWith("END") ? END : WITHIN;
    }

    /** Tells whether a utility statement is {@code VACUUM}, which like a definition cannot run in a transaction. */
    static boolean isVacuum(StatementKind kind, String sql) {
        return kind == StatementKind.UTILITY && leadingWords(sql).startsWith("VACUUM");
    }

    /** Whether the statement only makes sense inside a transaction, which is then begun for it. */
    boolean needsTransaction() {
        return needsTransaction;
    }

    /** Whether a transaction is open after the statement, given whether one was open before. */
    boolean after(boolean inTransaction) {
        boolean unchanged = this == WITHIN || this == ROLLBACK_TO;
        return unchanged ? inTransaction : leavesTransaction;
    }

    /** Whether a failed transaction is still failed after the statement. */
    boolean keepsFailure() {
        return keepsFailure;
    }

    /** The statement without leading white space and comments, in upper case. */
    private static String leadingWords(String sql) {
        String rest = sql.stripLeading();
        while (rest.startsWith("--") || rest.startsWith("/*")) {
            int end = rest.startsWith("--") ? rest.indexOf('\n') : rest.indexOf("*/");
            if (end < 0) {
                return "";
            }
            int skipped = rest.startsWith("--") ? 1 : 2;
            rest = rest.substring(end + skipped).stripLeading();
        }
        return rest.toUpperCase(Locale.ROOT);
    }
}
