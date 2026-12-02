/**
 * Page-level storage: the {@link be.imgn.mimir.storage.PageStore} SPI, the buffer pool, heap pages
 * and B+tree indexes.
 *
 * <p>This is the lowest layer. It knows nothing about SQL, types or transactions and must not
 * depend on any other engine package except the public exception types. Code above this layer
 * must not assume that a {@code PageStore} is backed by a file.
 */
@NullMarked
package be.imgn.mimir.storage;

import org.jspecify.annotations.NullMarked;
