/**
 * Public API of the Mimir database engine.
 *
 * <p>This is the only exported package. It must not depend on {@code java.sql}: JDBC lives in the
 * {@code mimir-jdbc} module, which is written against this API alone.
 */
@NullMarked
package be.imgn.mimir;

import org.jspecify.annotations.NullMarked;
