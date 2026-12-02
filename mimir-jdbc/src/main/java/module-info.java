import be.imgn.mimir.jdbc.MimirDriver;
import java.sql.Driver;

/** JDBC driver for the Mimir SQL database engine. */
module be.imgn.mimir.jdbc {
    requires transitive java.sql;
    requires transitive be.imgn.mimir;
    requires static transitive org.jspecify;

    exports be.imgn.mimir.jdbc;

    provides Driver with
            MimirDriver;
}
