package be.imgn.mimir.engine;

import be.imgn.mimir.MimirException;
import be.imgn.mimir.Result;
import be.imgn.mimir.Session;
import be.imgn.mimir.SqlState;
import org.jspecify.annotations.Nullable;

/** A session of an embedded database. */
final class EngineSession implements Session {

    private final Engine engine;
    private boolean closed;

    EngineSession(Engine engine) {
        this.engine = engine;
    }

    @Override
    public Result execute(String sql, @Nullable Object... parameters) {
        if (closed) {
            throw new MimirException(SqlState.CONNECTION_DOES_NOT_EXIST, "the session is closed");
        }
        return engine.execute(sql, parameters);
    }

    @Override
    public void close() {
        closed = true;
    }
}
