/**
 * The Mimir SQL database engine.
 *
 * <p>Only {@code be.imgn.mimir} is API; every other package is internal.
 */
module be.imgn.mimir {
    requires static transitive org.jspecify;

    exports be.imgn.mimir;
}
