package be.imgn.mimir.engine;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.PreparedQuery;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import be.imgn.mimir.exec.Prepared;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * A session of an embedded database.
 *
 * <p>The session keeps the statements it executed most recently, by SQL text, so a repeated text is neither parsed nor,
 * for a query, planned again. The cache is the session's own because a plan serves one execution at a time.
 */
final class EngineSession implements Session {

    private static final int CACHED_STATEMENTS = 256;
    private static final float LOAD_FACTOR = 0.75f;

    private final Engine engine;
    private final Map<String, Prepared> cache = new LinkedHashMap<>(CACHED_STATEMENTS, LOAD_FACTOR, true);
    private boolean closed;

    EngineSession(Engine engine) {
        this.engine = engine;
    }

    @Override
    public Result execute(String sql, @Nullable Object... parameters) {
        return engine.execute(prepared(sql), parameters);
    }

    @Override
    public PreparedQuery prepare(String sql) {
        return new Handle(prepared(sql));
    }

    @Override
    public void close() {
        closed = true;
        cache.clear();
    }

    private Prepared prepared(String sql) {
        requireOpen();
        Prepared prepared = cache.get(sql);
        if (prepared == null) {
            prepared = engine.prepare(sql);
            cache.put(sql, prepared);
            if (cache.size() > CACHED_STATEMENTS) {
                Iterator<String> eldest = cache.keySet().iterator();
                eldest.next();
                eldest.remove();
            }
        }
        return prepared;
    }

    private void requireOpen() {
        if (closed) {
            throw new MimirException(SqlState.CONNECTION_DOES_NOT_EXIST, "the session is closed");
        }
    }

    /** A prepared statement handed to the client. */
    private final class Handle implements PreparedQuery {
        private final Prepared prepared;
        private boolean released;

        Handle(Prepared prepared) {
            this.prepared = prepared;
        }

        @Override
        public int parameterCount() {
            return prepared.parameterCount();
        }

        @Override
        public Result execute(@Nullable Object... parameters) {
            requireOpen();
            if (released) {
                throw new MimirException(SqlState.INVALID_SQL_STATEMENT_NAME, "the prepared statement is closed");
            }
            return engine.execute(prepared, parameters);
        }

        @Override
        public void close() {
            released = true;
        }
    }
}
