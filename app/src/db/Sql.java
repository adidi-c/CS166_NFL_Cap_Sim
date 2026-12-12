package db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

// Small wrappers around PreparedStatement, so a query is just its SQL, its arguments and how to
// read the result. The arguments fill in the ?s in order.
//
// Each method comes twice: one runs on a connection you already have (inside Tx.run, where it
// has to be the same connection), and one opens its own and closes it when it's done.
public final class Sql {

    // reads the whole result, e.g. ResultSetTableModel::of
    @FunctionalInterface
    public interface Reader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    // reads the row the result is on right now
    @FunctionalInterface
    public interface Row<T> {
        T read(ResultSet rs) throws SQLException;
    }

    // A value bound with a fixed SQL type. Needed for a null where the driver can't tell the type
    // on its own, like "?::bigint IS NULL" or a nullable smallint column.
    public record Typed(Object value, int sqlType) {}

    private Sql() {}

    public static Typed typed(Object value, int sqlType) {
        return new Typed(value, sqlType);
    }

    public static <T> T query(Connection c, String sql, Reader<T> reader, Object... args)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                return reader.read(rs);
            }
        }
    }

    public static <T> T query(String sql, Reader<T> reader, Object... args) throws SQLException {
        try (Connection c = Database.get().open()) {
            return query(c, sql, reader, args);
        }
    }

    // every row, in the order the query gives them
    public static <T> List<T> list(Connection c, String sql, Row<T> row, Object... args)
            throws SQLException {
        return query(c, sql, rs -> {
            List<T> out = new ArrayList<>();
            while (rs.next()) out.add(row.read(rs));
            return out;
        }, args);
    }

    public static <T> List<T> list(String sql, Row<T> row, Object... args) throws SQLException {
        try (Connection c = Database.get().open()) {
            return list(c, sql, row, args);
        }
    }

    // the first row, or null if there isn't one
    public static <T> T one(Connection c, String sql, Row<T> row, Object... args) throws SQLException {
        return query(c, sql, rs -> rs.next() ? row.read(rs) : null, args);
    }

    public static <T> T one(String sql, Row<T> row, Object... args) throws SQLException {
        try (Connection c = Database.get().open()) {
            return one(c, sql, row, args);
        }
    }

    // INSERT, UPDATE or DELETE; returns how many rows it touched
    public static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            return ps.executeUpdate();
        }
    }

    public static int update(String sql, Object... args) throws SQLException {
        try (Connection c = Database.get().open()) {
            return update(c, sql, args);
        }
    }

    // a bigint column that can be null; getLong alone would turn null into 0
    public static Long longOrNull(ResultSet rs, int col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static void bind(PreparedStatement ps, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Typed t) ps.setObject(i + 1, t.value(), t.sqlType());
            else ps.setObject(i + 1, args[i]);
        }
    }
}
