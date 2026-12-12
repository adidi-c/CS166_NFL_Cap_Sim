package dao;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.List;
import core.Rejected;
import core.Session;
import db.Database;
import db.Sql;
import db.Tx;

// App users. Only admins can add, change or delete them, and that's checked here as well as on
// the screen.
//
// Duplicate usernames and emails aren't looked for ahead of time. The UNIQUE constraints refuse
// them and DbErrors turns the constraint name into the message, same for the email CHECK.
public final class UserDao {

    public static final List<String> ROLES = List.of("fan", "analyst", "admin");

    public record UserRow(int userId, String username, String displayName, String role) {
        // The built-in users are just called Admin, Analyst and Fan, so only add the role when the
        // name doesn't already say it (someone added on the Users tab, say).
        public String label() {
            return displayName.equalsIgnoreCase(role) ? displayName : displayName + " - " + role;
        }

        @Override
        public String toString() {
            return label();
        }
    }

    // one row of the Users tab, with how many saved scenarios they have
    public record User(int userId, String username, String displayName, String email, String role,
                       String favoriteTeam, int scenarios) {}

    // the editable fields; userId is null for a new user
    public record UserForm(Integer userId, String username, String displayName, String email,
                           String role, String favoriteTeam) {}

    private UserDao() {}

    // everyone for the login box, admins first, then analysts, then fans
    public static List<UserRow> listForPicker() throws SQLException {
        String sql = """
            SELECT user_id, username, display_name, role
            FROM app_user
            ORDER BY CASE role WHEN 'admin' THEN 0 WHEN 'analyst' THEN 1 ELSE 2 END, display_name
            """;
        return Sql.list(sql, rs -> new UserRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4)));
    }

    // a LEFT JOIN so someone with no scenarios still shows up, with 0
    private static final String USER_SELECT = """
            SELECT u.user_id, u.username, u.display_name, u.email, u.role, u.favorite_team_id,
                   count(s.scenario_id) AS scenarios
            FROM app_user u
            LEFT JOIN scenario s ON s.user_id = u.user_id
            """;

    private static User user(ResultSet rs) throws SQLException {
        return new User(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getInt(7));
    }

    // everyone, admins first, then analysts, then fans
    public static List<User> list() throws SQLException {
        String sql = USER_SELECT + """
            GROUP BY u.user_id
            ORDER BY CASE u.role WHEN 'admin' THEN 0 WHEN 'analyst' THEN 1 ELSE 2 END, u.username
            """;
        return Sql.list(sql, UserDao::user);
    }

    // one user, or null if they've been deleted
    public static User get(int userId) throws SQLException {
        String sql = USER_SELECT + """
            WHERE u.user_id = ?
            GROUP BY u.user_id
            """;
        return Sql.one(sql, UserDao::user, userId);
    }

    // How many saved scenarios would go with this user, for the confirmation. Says no straight
    // away if it's you, so you aren't asked to confirm something that won't happen.
    public static int checkDelete(int userId) throws SQLException, Rejected {
        adminsOnly();
        notYourself(userId);
        return Sql.one("SELECT count(*) FROM scenario WHERE user_id = ?", rs -> rs.getInt(1), userId);
    }

    public static int insert(UserForm f) throws SQLException, Rejected {
        adminsOnly();
        String sql = """
            INSERT INTO app_user (username, display_name, email, role, favorite_team_id)
            VALUES (?, ?, ?, ?, ?)
            RETURNING user_id
            """;
        return Sql.one(sql, rs -> rs.getInt(1), f.username(), f.displayName(), f.email(), f.role(),
                Sql.typed(f.favoriteTeam(), Types.VARCHAR));
    }

    // Taking admin away from someone is checked against the other admins in the same transaction,
    // so two admins demoting each other at once can't leave nobody in charge.
    public static void update(UserForm f) throws SQLException, Rejected {
        adminsOnly();
        try (Connection c = Database.get().open()) {
            Tx.run(c, conn -> {
                if (!"admin".equals(f.role())) keepAnAdmin(conn, f.userId(), f.username(), "change their role");
                String oldRole = Sql.one(conn, "SELECT role FROM app_user WHERE user_id = ? FOR UPDATE",
                        rs -> rs.getString(1), f.userId());
                if (oldRole == null) throw new Rejected("That user was deleted by someone else.");
                if (f.userId() == Session.userId() && !oldRole.equals(f.role())) {
                    throw new Rejected("You can't change your own role. Ask another admin to do it.");
                }
                Sql.update(conn, """
                        UPDATE app_user
                        SET username = ?, display_name = ?, email = ?, role = ?, favorite_team_id = ?
                        WHERE user_id = ?
                        """, f.username(), f.displayName(), f.email(), f.role(),
                        Sql.typed(f.favoriteTeam(), Types.VARCHAR), f.userId());
                return null;
            });
        }
    }

    // Their scenarios go with them: scenario cascades from app_user, and scenario_move from scenario.
    public static void delete(int userId, String username) throws SQLException, Rejected {
        adminsOnly();
        notYourself(userId);
        try (Connection c = Database.get().open()) {
            Tx.run(c, conn -> {
                keepAnAdmin(conn, userId, username, "delete them");
                if (Sql.update(conn, "DELETE FROM app_user WHERE user_id = ?", userId) == 0) {
                    throw new Rejected("That user was already deleted.");
                }
                return null;
            });
        }
    }

    // Refuses if userId is the only admin left. The admins stay locked until the transaction ends,
    // so a second admin can't be removed at the same time. Locking them in id order, and before
    // anything else, keeps two of these from deadlocking each other.
    private static void keepAnAdmin(Connection c, int userId, String username, String action)
            throws SQLException, Rejected {
        List<Integer> admins = Sql.list(c,
                "SELECT user_id FROM app_user WHERE role = 'admin' ORDER BY user_id FOR UPDATE",
                rs -> rs.getInt(1));
        if (admins.size() == 1 && admins.get(0) == userId) {
            throw new Rejected(username + " is the last admin. Make someone else an admin before you "
                               + action + ".");
        }
    }

    private static void notYourself(int userId) throws Rejected {
        if (userId == Session.userId()) throw new Rejected("You can't delete yourself.");
    }

    private static void adminsOnly() throws Rejected {
        if (!Session.isAdmin()) throw new Rejected("Only admins can manage users.");
    }
}
