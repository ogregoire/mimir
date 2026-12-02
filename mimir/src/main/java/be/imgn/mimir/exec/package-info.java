/**
 * Query planning and execution.
 *
 * <p>Statements are compiled against the catalog into trees of pull-based {@link
 * be.imgn.mimir.exec.Operator operators}, with expressions compiled to {@link
 * be.imgn.mimir.exec.Eval} closures. Rows are {@code Object[]} for now; see the roadmap for the
 * planned move to evaluation over binary tuples.
 */
@NullMarked
package be.imgn.mimir.exec;

import org.jspecify.annotations.NullMarked;
