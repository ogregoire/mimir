/**
 * Schema objects and their persistence.
 *
 * <p>The catalog is stored like SQLite's master table: one row per object holding the text of
 * the statement that created it and the page where its data starts. Opening a database parses
 * those statements again. Depends on storage, types and the SQL front-end; knows nothing about
 * execution.
 */
@NullMarked
package be.imgn.mimir.catalog;

import org.jspecify.annotations.NullMarked;
