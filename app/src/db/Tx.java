package db;

import java.sql.Connection;
import java.sql.SQLException;
import core.Rejected;

// Runs a block of work as one transaction: it all commits, or none of it does.
//
// The service methods (sign, cut, trade, ...) never commit on their own. Whoever calls them
// decides, which is how the simulator can run the exact same code and then roll it back.
public final class Tx {

    @FunctionalInterface
    public interface SqlWork<T> {
        T run(Connection c) throws SQLException, Rejected;
    }

    private Tx() {}

    public static <T> T run(Connection c, SqlWork<T> work) throws SQLException, Rejected {
        boolean oldAutoCommit = c.getAutoCommit();
        c.setAutoCommit(false);
        try {
            T result = work.run(c);
            c.commit();
            return result;
        } catch (Throwable t) {
            try {
                c.rollback();
            } catch (SQLException rollbackFailed) {
                t.addSuppressed(rollbackFailed);
            }
            throw t;
        } finally {
            try {
                c.setAutoCommit(oldAutoCommit);
            } catch (SQLException ignored) {
                // the connection is probably gone; the caller closes it anyway
            }
        }
    }
}
