/** Benchmarks of the Mimir SQL database engine and of its JDBC driver. */
module be.imgn.mimir.benchmarks {
    requires be.imgn.mimir;
    requires be.imgn.mimir.jdbc;
    requires java.sql;
    requires jdk.jfr;
    requires static org.jspecify;
}
