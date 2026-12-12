package service;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import core.Rejected;
import core.Session;
import dao.ScenarioDao;
import dao.ScenarioDao.Move;
import dao.ScenarioDao.Scenario;
import db.Database;
import db.Sql;

// Plays a scenario's moves through CapMoves, which is the same code a real cut or restructure
// uses, and reports what they did to the team's cap. Then the transaction is rolled back, so a
// simulation never leaves anything behind. An admin can also keep the changes ("apply for real"),
// which commits instead.
//
// The before and after numbers are both read on the connection that made the moves. That's the
// only way the second read sees changes nobody has committed.
public final class Simulator {

    // How many seasons a scenario looks at, counting its own. The cap view stops at 2028, so a
    // scenario for a later season simply gets fewer rows.
    private static final int SEASONS_SHOWN = 3;

    // One season of the result. before and after are what the Scenarios tab headlines: the
    // OverTheCap figure when there is one (overTheCap is true), otherwise our own. change and
    // deadAdded always come from our own rows, since they're the only ones that move.
    public record SimRow(int season, long before, long after, long change, long deadAdded,
                         boolean overTheCap) {}

    // moves is how many moves were played, and committed is true only after an apply
    public record SimResult(List<SimRow> rows, int moves, boolean committed) {}

    // a team's cap for one season, straight from v_team_cap; reported is null with no OTC report
    private record SeasonCap(int season, long live, Long reported, long deadMoney) {}

    private Simulator() {}

    // Runs scenarioId's moves. Without applyForReal everything is rolled back at the end; with it
    // (admins only) everything is committed. A move the rules refuse stops the run, rolls back
    // whatever the earlier moves did, and is named in the message.
    public static SimResult run(int scenarioId, boolean applyForReal) throws SQLException, Rejected {
        if (applyForReal && !Session.isAdmin()) {
            throw new Rejected("Only admins can apply a scenario.");
        }
        Scenario scenario = ScenarioDao.find(scenarioId);
        if (scenario == null) throw new Rejected("That scenario was already deleted.");
        List<Move> moves = ScenarioDao.moves(scenarioId, scenario.season());
        if (moves.isEmpty()) throw new Rejected("This scenario has no moves yet. Add one first.");

        boolean committed = false;
        try (Connection c = Database.get().open()) {
            c.setAutoCommit(false);
            try {
                List<SeasonCap> before = readCaps(c, scenario);
                for (int i = 0; i < moves.size(); i++) {
                    play(c, scenario.season(), moves.get(i), i + 1);
                }
                List<SeasonCap> after = readCaps(c, scenario);

                if (applyForReal) {
                    c.commit();
                    committed = true;
                }
                return new SimResult(rows(before, after), moves.size(), committed);
            } finally {
                // anything that didn't commit, including a failure half way through, is undone
                if (!committed) rollBack(c);
            }
        }
    }

    // If the rollback itself fails the connection is gone, and closing it makes the server drop
    // the transaction anyway. Saying so here would only hide the error that got us here.
    private static void rollBack(Connection c) {
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // see above
        }
    }

    // makes one move for real on this connection; n is its place in the table, for the message
    private static void play(Connection c, int season, Move move, int n) throws SQLException, Rejected {
        try {
            switch (move.type()) {
                case CUT_PRE_JUNE1 -> CapMoves.cut(c, move.contractId(), season, false);
                case CUT_POST_JUNE1 -> CapMoves.cut(c, move.contractId(), season, true);
                case RESTRUCTURE -> CapMoves.restructure(c, move.contractId(), season, move.amount());
            }
        } catch (Rejected r) {
            throw new Rejected("Move " + n + " (" + move.player() + ", " + kind(move) + ") failed: "
                               + r.getMessage());
        }
    }

    // "cut before June 1", "restructure"
    private static String kind(Move move) {
        String label = move.type().toString();
        return Character.toLowerCase(label.charAt(0)) + label.substring(1);
    }

    private static List<SeasonCap> readCaps(Connection c, Scenario s) throws SQLException {
        String sql = """
            SELECT season, cap_space, reported_cap_space, dead_money FROM v_team_cap
            WHERE team_id = ? AND season BETWEEN ? AND ?
            ORDER BY season
            """;
        return Sql.list(c, sql, rs -> new SeasonCap(rs.getInt(1), rs.getLong(2), Sql.longOrNull(rs, 3),
                rs.getLong(4)), s.team(), s.season(), s.season() + SEASONS_SHOWN - 1);
    }

    private static List<SimRow> rows(List<SeasonCap> before, List<SeasonCap> after) {
        Map<Integer, SeasonCap> later = new HashMap<>();
        after.forEach(a -> later.put(a.season(), a));
        return before.stream().map(b -> {
            SeasonCap a = later.get(b.season());
            long change = a.live() - b.live();
            // OverTheCap's published number is the headline, and our change is added on to it
            long start = b.reported() != null ? b.reported() : b.live();
            return new SimRow(b.season(), start, start + change, change,
                              a.deadMoney() - b.deadMoney(), b.reported() != null);
        }).toList();
    }
}
