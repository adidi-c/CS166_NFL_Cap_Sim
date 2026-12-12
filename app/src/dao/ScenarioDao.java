package dao;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.List;
import core.Rejected;
import core.Session;
import db.Database;
import db.Sql;
import db.Tx;
import service.CapMoves;

// Saved scenarios and their moves. Everyone can build their own, and admins can change anyone's.
// That check is part of the SQL here, so it holds no matter which screen is asking.
//
// A move is only a note of what to try. Nothing in here writes to contracts or dead money.
public final class ScenarioDao {

    public static final int MIN_NAME = 3;
    public static final int MAX_NAME = 80;

    // a scenario can be for this season or one of the two after it, which have projected caps
    public static final List<Integer> SEASONS =
            List.of(Session.CURRENT_SEASON, Session.CURRENT_SEASON + 1, Session.CURRENT_SEASON + 2);

    // one row of the scenario list
    public record Scenario(int id, String name, String description, String team, int season,
                           int ownerId, String owner, int moves, OffsetDateTime created) {}

    // the three kinds of move, with the code the database stores for each
    public enum MoveType {
        CUT_PRE_JUNE1("cut_pre_june1", "Cut before June 1"),
        CUT_POST_JUNE1("cut_post_june1", "Cut after June 1"),
        RESTRUCTURE("restructure", "Restructure");

        private final String code;
        private final String label;

        MoveType(String code, String label) {
            this.code = code;
            this.label = label;
        }

        public static MoveType of(String code) {
            for (MoveType t : values()) {
                if (t.code.equals(code)) return t;
            }
            throw new IllegalArgumentException("Unknown move type: " + code);
        }

        @Override
        public String toString() {
            return label;
        }
    }

    // One planned move. amount is only set for a restructure. The cap hit and base salary are the
    // contract's numbers today for the scenario's season, and null if it has no year then any more.
    public record Move(int contractId, String player, String position, MoveType type, Long amount,
                       Long capNumber, Long baseSalary) {}

    // one choice in the "Add move" dropdown, with the money for the scenario's season
    public record Eligible(int contractId, String player, String position, Long capNumber, long baseSalary) {
        @Override
        public String toString() {
            return ContractDao.choiceLabel(player, position, capNumber);
        }
    }

    // the team and season a scenario is for
    private record Target(String team, int season) {}

    private ScenarioDao() {}

    // the columns of a scenario row, with how many moves it has
    private static final String SCENARIO_SELECT = """
            SELECT s.scenario_id, s.name, s.description, s.team_id AS team, s.season,
                   s.user_id, u.username AS owner, count(m.contract_id) AS moves, s.created_at
            FROM scenario s JOIN app_user u USING (user_id)
            LEFT JOIN scenario_move m USING (scenario_id)
            """;

    private static Scenario scenario(ResultSet rs) throws SQLException {
        return new Scenario(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                rs.getInt(6), rs.getString(7), rs.getInt(8), rs.getObject(9, OffsetDateTime.class));
    }

    // newest first; with all off, only the given user's
    public static List<Scenario> list(boolean all, int userId) throws SQLException {
        String sql = SCENARIO_SELECT + """
            WHERE ? OR s.user_id = ?
            GROUP BY s.scenario_id, u.username
            ORDER BY s.created_at DESC, s.scenario_id DESC
            """;
        return Sql.list(sql, ScenarioDao::scenario, all, userId);
    }

    // one scenario, or null if it isn't there (any more)
    public static Scenario find(int scenarioId) throws SQLException {
        String sql = SCENARIO_SELECT + """
            WHERE s.scenario_id = ?
            GROUP BY s.scenario_id, u.username
            """;
        return Sql.one(sql, ScenarioDao::scenario, scenarioId);
    }

    // The name without its outer spaces, or the reason it won't do. The database takes any text,
    // so this is the only place the length is checked.
    public static String checkName(String name) throws Rejected {
        String n = name == null ? "" : name.trim();
        if (n.length() < MIN_NAME || n.length() > MAX_NAME) {
            throw new Rejected("The name has to be " + MIN_NAME + " to " + MAX_NAME + " characters.");
        }
        return n;
    }

    // a new, empty scenario owned by whoever is logged in; returns its id
    public static int create(String teamId, int season, String name, String description)
            throws SQLException, Rejected {
        String checked = checkName(name);
        if (!SEASONS.contains(season)) {
            throw new Rejected("Scenarios can be for " + SEASONS.get(0) + " to "
                               + SEASONS.get(SEASONS.size() - 1) + ".");
        }
        String sql = "INSERT INTO scenario (user_id, team_id, season, name, description) "
                     + "VALUES (?, ?, ?, ?, ?) RETURNING scenario_id";
        return Sql.one(sql, rs -> rs.getInt(1), Session.userId(), teamId, season, checked,
                Sql.typed(blankToNull(description), Types.VARCHAR));
    }

    // changes the name and description; the team and season stay, since the moves depend on them
    public static void rename(int scenarioId, String name, String description)
            throws SQLException, Rejected {
        String checked = checkName(name);
        String sql = "UPDATE scenario SET name = ?, description = ? "
                     + "WHERE scenario_id = ? AND (user_id = ? OR ?)";
        try (Connection c = Database.get().open()) {
            if (Sql.update(c, sql, checked, Sql.typed(blankToNull(description), Types.VARCHAR), scenarioId,
                           Session.userId(), Session.isAdmin()) == 0) {
                throw refusal(c, scenarioId);
            }
        }
    }

    // the moves go with it, through the cascade on scenario_move
    public static void delete(int scenarioId) throws SQLException, Rejected {
        String sql = "DELETE FROM scenario WHERE scenario_id = ? AND (user_id = ? OR ?)";
        try (Connection c = Database.get().open()) {
            if (Sql.update(c, sql, scenarioId, Session.userId(), Session.isAdmin()) == 0) {
                throw refusal(c, scenarioId);
            }
        }
    }

    public static int moveCount(int scenarioId) throws SQLException {
        return Sql.one("SELECT count(*) FROM scenario_move WHERE scenario_id = ?", rs -> rs.getInt(1),
                scenarioId);
    }

    // a scenario's moves, biggest cap hit first
    public static List<Move> moves(int scenarioId, int season) throws SQLException {
        String sql = """
            SELECT m.contract_id, p.full_name AS player, p.position, m.move_type AS move,
                   m.converted_amount AS amount, cy.cap_number, cy.base_salary
            FROM scenario_move m
            JOIN contract c USING (contract_id)
            JOIN player p USING (player_id)
            LEFT JOIN contract_year cy ON cy.contract_id = m.contract_id AND cy.season = ?
            WHERE m.scenario_id = ?
            ORDER BY cy.cap_number DESC NULLS LAST, p.full_name
            """;
        return Sql.list(sql, rs -> new Move(rs.getInt(1), rs.getString(2), rs.getString(3),
                MoveType.of(rs.getString(4)), Sql.longOrNull(rs, 5), Sql.longOrNull(rs, 6),
                Sql.longOrNull(rs, 7)), season, scenarioId);
    }

    // The contracts a scenario can still take a move on: active, real, on its team in its season,
    // and not already in it. Biggest cap hit first.
    public static List<Eligible> eligible(int scenarioId) throws SQLException {
        String sql = """
            SELECT c.contract_id, p.full_name, p.position, cy.cap_number, cy.base_salary
            FROM scenario s
            JOIN contract_year cy ON cy.season = s.season AND cy.team_id = s.team_id
            JOIN contract c ON c.contract_id = cy.contract_id
            JOIN player p USING (player_id)
            WHERE s.scenario_id = ? AND c.is_active AND NOT c.is_synthetic
              AND NOT EXISTS (SELECT 1 FROM scenario_move m
                              WHERE m.scenario_id = s.scenario_id AND m.contract_id = c.contract_id)
            ORDER BY cy.cap_number DESC NULLS LAST, p.full_name
            """;
        // void years have no base salary, which reads as 0 here, same as in CapMoves
        return Sql.list(sql, rs -> new Eligible(rs.getInt(1), rs.getString(2), rs.getString(3),
                Sql.longOrNull(rs, 4), rs.getLong(5)), scenarioId);
    }

    // Adds one move. The contract has to be one eligible() would offer, and a restructure has to
    // pass the same limit as a real one. amount is ignored for a cut.
    public static void addMove(int scenarioId, int contractId, MoveType type, Long amount)
            throws SQLException, Rejected {
        try (Connection c = Database.get().open()) {
            Tx.run(c, conn -> {
                Target target = lockOwn(conn, scenarioId);
                long base = baseSalary(conn, target, contractId);
                Long converted = null;
                if (type == MoveType.RESTRUCTURE) {
                    if (amount == null) throw new Rejected("Enter a dollar amount.");
                    CapMoves.checkRestructureAmount(base, target.season(), amount);
                    converted = amount;
                }
                // a contract that's already in the scenario trips the primary key
                int added = Sql.update(conn, """
                        INSERT INTO scenario_move (scenario_id, contract_id, move_type, converted_amount)
                        SELECT scenario_id, ?, ?, ? FROM scenario
                        WHERE scenario_id = ? AND (user_id = ? OR ?)
                        """, contractId, type.code, Sql.typed(converted, Types.BIGINT), scenarioId,
                        Session.userId(), Session.isAdmin());
                if (added == 0) throw refusal(conn, scenarioId);
                return null;
            });
        }
    }

    public static void removeMove(int scenarioId, int contractId) throws SQLException, Rejected {
        String sql = """
            DELETE FROM scenario_move m USING scenario s
            WHERE s.scenario_id = m.scenario_id AND m.scenario_id = ? AND m.contract_id = ?
              AND (s.user_id = ? OR ?)
            """;
        try (Connection c = Database.get().open()) {
            if (Sql.update(c, sql, scenarioId, contractId, Session.userId(), Session.isAdmin()) == 0) {
                // either it isn't theirs to change, or the move is already gone
                lockOwn(c, scenarioId);
                throw new Rejected("That move was already removed.");
            }
        }
    }

    // The scenario's team and season, as long as the logged in user may change it. Inside a
    // transaction this also stops it being deleted until the move is in.
    private static Target lockOwn(Connection c, int scenarioId) throws SQLException, Rejected {
        Target t = Sql.one(c, "SELECT team_id, season FROM scenario "
                              + "WHERE scenario_id = ? AND (user_id = ? OR ?) FOR UPDATE",
                rs -> new Target(rs.getString(1), rs.getInt(2)),
                scenarioId, Session.userId(), Session.isAdmin());
        if (t == null) throw refusal(c, scenarioId);
        return t;
    }

    // the contract's base salary in the scenario's season, if it's one the scenario can use
    private static long baseSalary(Connection c, Target t, int contractId) throws SQLException, Rejected {
        Long base = Sql.one(c, """
                SELECT cy.base_salary
                FROM contract c
                JOIN contract_year cy ON cy.contract_id = c.contract_id AND cy.season = ? AND cy.team_id = ?
                WHERE c.contract_id = ? AND c.is_active AND NOT c.is_synthetic
                """, rs -> rs.getLong(1), t.season(), t.team(), contractId);
        if (base == null) {
            throw new Rejected("That isn't an active contract on " + t.team() + " in " + t.season() + ".");
        }
        return base;
    }

    // why nothing changed: either the scenario isn't there any more, or it's someone else's
    private static Rejected refusal(Connection c, int scenarioId) throws SQLException {
        boolean there = Sql.one(c, "SELECT 1 FROM scenario WHERE scenario_id = ?", rs -> true, scenarioId) != null;
        return new Rejected(there ? "You can only change your own scenarios." : "That scenario was already deleted.");
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
