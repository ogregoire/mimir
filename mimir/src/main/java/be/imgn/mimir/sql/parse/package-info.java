/**
 * The hand-written SQL lexer and parser.
 *
 * <p>Turns SQL text into {@code be.imgn.mimir.sql.ast} records. Table-driven where a switch would
 * be large: token classes, keywords, operator precedences and statement dispatch are all lookups.
 * Depends only on the AST and type packages.
 */
@NullMarked
package be.imgn.mimir.sql.parse;

import org.jspecify.annotations.NullMarked;
