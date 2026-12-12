package dao;

import java.sql.Date;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import core.Rejected;
import core.Session;
import db.Sql;
import ui.ResultSetTableModel;

// Player search, add, edit and delete.
public final class PlayerDao {

    public static final int SEARCH_LIMIT = 500;

    // the editable fields of a player; playerId and idSource are null for a new one
    public record PlayerForm(String playerId, String fullName, String position, LocalDate birthDate,
                             String college, Integer heightIn, Integer weightLb, String idSource) {}

    private static List<String> positions;

    private PlayerDao() {}

    public static synchronized List<String> positions() throws SQLException {
        if (positions == null) {
            positions = List.copyOf(Sql.list(
                    "SELECT DISTINCT position FROM player WHERE position IS NOT NULL ORDER BY 1",
                    rs -> rs.getString(1)));
        }
        return positions;
    }

    // Every filter is optional (null means "any"). The team is where the player's active contract
    // is charged this season, so a traded player shows up under his new team. Asks for one row
    // more than the limit so the screen can tell when there were more matches.
    public static ResultSetTableModel search(String name, String position, String team, Long minApy)
            throws SQLException {
        String sql = """
            SELECT p.player_id, p.full_name AS name, p.position, cur.team_id AS team, cur.apy,
                   p.college, p.birth_date
            FROM player p
            LEFT JOIN LATERAL (
                SELECT COALESCE(cy.team_id, c.team_id) AS team_id, c.apy
                FROM contract c
                LEFT JOIN contract_year cy ON cy.contract_id = c.contract_id AND cy.season = ?
                WHERE c.player_id = p.player_id AND c.is_active AND NOT c.is_synthetic
            ) cur ON true
            WHERE (?::text   IS NULL OR p.full_name ILIKE '%' || ? || '%')
              AND (?::text   IS NULL OR p.position = ?)
              AND (?::text   IS NULL OR cur.team_id = ?)
              AND (?::bigint IS NULL OR cur.apy >= ?)
            ORDER BY cur.apy DESC NULLS LAST, p.full_name
            LIMIT ?
            """;
        Sql.Typed pattern = Sql.typed(likeText(name), Types.VARCHAR);
        Sql.Typed pos = Sql.typed(position, Types.VARCHAR);
        Sql.Typed onTeam = Sql.typed(team, Types.VARCHAR);
        Sql.Typed apy = Sql.typed(minApy, Types.BIGINT);
        return Sql.query(sql, ResultSetTableModel::of, Session.CURRENT_SEASON, pattern, pattern,
                pos, pos, onTeam, onTeam, apy, apy, SEARCH_LIMIT + 1);
    }

    // Players with no active contract, for the Sign form's picker. Same matching as search(),
    // but with the age and the team on his latest roster spot, and the most recently active
    // players first so retired ones don't crowd out this year's free agents.
    public static ResultSetTableModel searchFreeAgents(String name) throws SQLException {
        String sql = """
            SELECT p.player_id, p.full_name AS name, p.position,
                   date_part('year', age(p.birth_date))::int AS age,
                   last.team_id AS last_team
            FROM player p
            LEFT JOIN LATERAL (
                SELECT c.apy
                FROM contract c
                WHERE c.player_id = p.player_id AND c.is_active AND NOT c.is_synthetic
            ) cur ON true
            LEFT JOIN (
                SELECT DISTINCT ON (player_id) player_id, season, team_id
                FROM roster_spot
                ORDER BY player_id, season DESC, team_id
            ) last ON last.player_id = p.player_id
            WHERE (?::text IS NULL OR p.full_name ILIKE '%' || ? || '%')
              AND cur.apy IS NULL
            ORDER BY last.season DESC NULLS LAST, p.full_name
            LIMIT ?
            """;
        Sql.Typed pattern = Sql.typed(likeText(name), Types.VARCHAR);
        return Sql.query(sql, ResultSetTableModel::of, pattern, pattern, SEARCH_LIMIT + 1);
    }

    // % and _ mean "anything" to ILIKE, so a name like "a_b" has to be escaped to mean itself
    private static String likeText(String name) {
        return name == null ? null
                : name.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public static PlayerForm get(String playerId) throws SQLException {
        String sql = """
            SELECT player_id, full_name, position, birth_date, college, height_in, weight_lb, id_source
            FROM player WHERE player_id = ?
            """;
        return Sql.one(sql, rs -> {
            Date born = rs.getDate(4);
            return new PlayerForm(rs.getString(1), rs.getString(2), rs.getString(3),
                    born == null ? null : born.toLocalDate(), rs.getString(5),
                    (Integer) rs.getObject(6), (Integer) rs.getObject(7), rs.getString(8));
        }, playerId);
    }

    public static ResultSetTableModel contracts(String playerId) throws SQLException {
        String sql = """
            SELECT contract_id, team_id AS team, year_signed, years, total_value, apy, guaranteed,
                   contract_type AS type, status, is_active AS active
            FROM contract WHERE player_id = ? AND NOT is_synthetic
            ORDER BY year_signed DESC NULLS LAST, contract_id DESC
            """;
        return Sql.query(sql, ResultSetTableModel::of, playerId);
    }

    // New players get the next APP-nnnnnn id, so they can never clash with an imported id.
    public static String insert(PlayerForm f) throws SQLException {
        String sql = """
            INSERT INTO player (player_id, full_name, position, birth_date, college, height_in, weight_lb, id_source)
            VALUES ('APP-' || lpad(nextval('player_app_seq')::text, 6, '0'), ?, ?, ?, ?, ?, ?, 'app')
            RETURNING player_id
            """;
        return Sql.one(sql, rs -> rs.getString(1), fields(f));
    }

    public static void update(PlayerForm f) throws SQLException, Rejected {
        String sql = """
            UPDATE player SET full_name = ?, position = ?, birth_date = ?, college = ?,
                              height_in = ?, weight_lb = ?
            WHERE player_id = ?
            """;
        if (Sql.update(sql, fields(f, f.playerId())) == 0) {
            throw new Rejected("That player was deleted by someone else. Search again.");
        }
    }

    // the editable fields in the order insert() and update() list them, then anything after
    private static Object[] fields(PlayerForm f, Object... more) {
        List<Object> args = new ArrayList<>(Arrays.asList(
                Sql.typed(f.fullName(), Types.VARCHAR),
                Sql.typed(f.position(), Types.VARCHAR),
                Sql.typed(f.birthDate(), Types.DATE),
                Sql.typed(f.college(), Types.VARCHAR),
                Sql.typed(f.heightIn(), Types.SMALLINT),
                Sql.typed(f.weightLb(), Types.SMALLINT)));
        args.addAll(Arrays.asList(more));
        return args.toArray();
    }

    // The foreign keys decide whether a player can go: anyone with contracts, roster spots, trades
    // or a draft pick is part of the history and stays. If the delete is refused, we count what's
    // holding him so the message can say exactly why.
    public static void delete(String playerId, String name) throws SQLException, Rejected {
        try {
            if (Sql.update("DELETE FROM player WHERE player_id = ?", playerId) == 0) {
                throw new Rejected("That player was already deleted.");
            }
        } catch (SQLException e) {
            if (!"23503".equals(e.getSQLState())) throw e;
            throw new Rejected("Can't delete " + name + ": he still has " + whatsLeft(playerId) + ".");
        }
    }

    private static String whatsLeft(String playerId) throws SQLException {
        String sql = """
            SELECT (SELECT count(*) FROM contract    WHERE player_id = ? AND NOT is_synthetic),
                   (SELECT count(DISTINCT season) FROM roster_spot WHERE player_id = ?),
                   (SELECT count(*) FROM trade_asset WHERE player_id = ?),
                   (SELECT count(*) FROM draft_pick  WHERE player_id = ?)
            """;
        List<String> parts = Sql.one(sql, rs -> {
            List<String> found = new ArrayList<>();
            add(found, rs.getInt(1), "contract", "contracts");
            add(found, rs.getInt(2), "season on a roster", "seasons on a roster");
            add(found, rs.getInt(3), "trade", "trades");
            add(found, rs.getInt(4), "draft pick", "draft picks");
            return found;
        }, playerId, playerId, playerId, playerId);
        if (parts.isEmpty()) return "records that point to him";
        if (parts.size() == 1) return parts.get(0);
        return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.get(parts.size() - 1);
    }

    private static void add(List<String> parts, int n, String one, String many) {
        if (n > 0) parts.add(n + " " + (n == 1 ? one : many));
    }
}
