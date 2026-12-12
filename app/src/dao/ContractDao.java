package dao;

import java.sql.SQLException;
import java.util.List;
import core.Money;
import db.Sql;
import ui.ResultSetTableModel;

// Contracts, contract years and the team cap sheet.
public final class ContractDao {

    // One row of v_team_cap. reportedCapSpace is OverTheCap's published number (only 2026 and 2027
    // have one); capSpace is worked out from our own contract years and dead money.
    public record CapSummary(long salaryCap, boolean projected, long adjustedCap, long activeCap,
                             long deadMoney, long capSpace, Long reportedCapSpace) {}

    // one choice in a "which player" dropdown; capNumber is for the season that was asked for
    public record ActiveContract(int contractId, String playerId, String player, String position,
                                 Long capNumber) {
        @Override
        public String toString() {
            return choiceLabel(player, position, capNumber);
        }
    }

    public record DeadMoneyRow(int season, String team, long amount, String reason) {}

    // one year of a contract, as much of it as the Restructure form needs
    public record YearPay(int season, long baseSalary, Long capNumber) {}

    private ContractDao() {}

    // how a contract reads in a dropdown: "Patrick Mahomes (QB), $34,653,888"
    static String choiceLabel(String player, String position, Long capNumber) {
        return player + (position == null ? "" : " (" + position + ")") + ", " + Money.format(capNumber);
    }

    public static CapSummary capSummary(String team, int season) throws SQLException {
        String sql = """
            SELECT salary_cap, cap_is_projected, adjusted_cap, active_cap, dead_money,
                   cap_space, reported_cap_space
            FROM v_team_cap WHERE team_id = ? AND season = ?
            """;
        return Sql.one(sql, rs -> new CapSummary(rs.getLong(1), rs.getBoolean(2), rs.getLong(3),
                rs.getLong(4), rs.getLong(5), rs.getLong(6), Sql.longOrNull(rs, 7)), team, season);
    }

    // every contract a team is carrying in a season, biggest cap hit first
    public static ResultSetTableModel capSheet(String team, int season) throws SQLException {
        String sql = """
            SELECT p.full_name AS player, p.position, c.contract_type AS type,
                   cy.base_salary, cy.prorated_bonus,
                   COALESCE(cy.roster_bonus, 0) + COALESCE(cy.option_bonus, 0) + COALESCE(cy.workout_bonus, 0)
                     + COALESCE(cy.per_game_roster_bonus, 0) + COALESCE(cy.other_bonus, 0) AS other_bonus,
                   cy.guaranteed_salary, cy.cap_number, cy.is_estimated AS estimated
            FROM contract_year cy
            JOIN contract c USING (contract_id)
            JOIN player p USING (player_id)
            WHERE cy.team_id = ? AND cy.season = ? AND NOT c.is_synthetic
            ORDER BY cy.cap_number DESC NULLS LAST, p.full_name
            """;
        return Sql.query(sql, ResultSetTableModel::of, team, season);
    }

    public static ResultSetTableModel deadMoney(String team, int season) throws SQLException {
        String sql = """
            SELECT p.full_name AS player, d.amount, d.reason, d.recorded_at
            FROM dead_money d
            JOIN contract c USING (contract_id)
            JOIN player p USING (player_id)
            WHERE d.team_id = ? AND d.season = ?
            ORDER BY d.amount DESC
            """;
        return Sql.query(sql, ResultSetTableModel::of, team, season);
    }

    // the year-by-year breakdown of one contract
    public static ResultSetTableModel years(int contractId) throws SQLException {
        String sql = """
            SELECT season, team_id AS team, base_salary, prorated_bonus, guaranteed_salary, cap_number,
                   is_void_year AS void, is_estimated AS estimated
            FROM contract_year WHERE contract_id = ? ORDER BY season
            """;
        return Sql.query(sql, ResultSetTableModel::of, contractId);
    }

    // the active contracts a team is carrying in a season, biggest cap hit first
    public static List<ActiveContract> activeOnTeam(String team, int season) throws SQLException {
        String sql = """
            SELECT c.contract_id, c.player_id, p.full_name, p.position, cy.cap_number
            FROM contract c
            JOIN contract_year cy ON cy.contract_id = c.contract_id AND cy.season = ? AND cy.team_id = ?
            JOIN player p USING (player_id)
            WHERE c.is_active AND NOT c.is_synthetic
            ORDER BY cy.cap_number DESC
            """;
        return Sql.list(sql, rs -> new ActiveContract(rs.getInt(1), rs.getString(2), rs.getString(3),
                rs.getString(4), Sql.longOrNull(rs, 5)), season, team);
    }

    // base salary and cap number for each year of a contract, from a season on
    public static List<YearPay> payFrom(int contractId, int season) throws SQLException {
        String sql = "SELECT season, base_salary, cap_number FROM contract_year "
                     + "WHERE contract_id = ? AND season >= ? ORDER BY season";
        // void years have no base salary, which reads as 0 here, same as in CapMoves
        return Sql.list(sql, rs -> new YearPay(rs.getInt(1), rs.getLong(2), Sql.longOrNull(rs, 3)),
                contractId, season);
    }

    // what's been recorded as dead money for one contract, oldest season first
    public static List<DeadMoneyRow> deadMoneyFor(int contractId) throws SQLException {
        String sql = "SELECT season, team_id, amount, reason FROM dead_money WHERE contract_id = ? ORDER BY season, team_id";
        return Sql.list(sql, rs -> new DeadMoneyRow(rs.getInt(1), rs.getString(2), rs.getLong(3),
                rs.getString(4)), contractId);
    }
}
