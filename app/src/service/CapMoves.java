package service;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import core.Money;
import core.Rejected;
import core.Session;
import db.Sql;

// Signing, cutting, trading and restructuring. Each one is a single transaction.
//
// None of these methods commit or roll back. The caller wraps them in Tx.run, which is also how
// the simulator can run the same code and then throw the result away.
public final class CapMoves {

    // in the order the Sign form lists them
    public static final List<String> CONTRACT_TYPES = List.of(
        "UFA", "SFA", "RFA", "ERFA", "UDFA", "Extension", "Franchise", "Transition", "Other");

    // the longest contract the app will sign
    public static final int MAX_YEARS = 7;

    // real moves happen this season or next: a new contract starts in one of these, and a trade
    // is dated in one
    public static final List<Integer> MOVE_SEASONS =
            List.of(Session.CURRENT_SEASON, Session.CURRENT_SEASON + 1);

    // a signing bonus is spread over at most this many years
    private static final int MAX_PRORATION_YEARS = 5;

    // a restructure has to leave at least this much base salary in the season
    private static final long MIN_BASE_AFTER_RESTRUCTURE = 1_000_000;

    private CapMoves() {}

    // What the admin types into the Sign form. Money is in whole dollars.
    public record Signing(String playerId, String teamId, int firstSeason, int years,
                          long totalValue, long guaranteed, long signingBonus, String contractType) {}

    // One season of a new contract, worked out but not saved yet.
    public record SigningYear(int season, long baseSalary, long proratedBonus,
                              long guaranteedSalary, long capNumber) {}

    // dead money (or a cap change) landing in one season
    public record SeasonAmount(int season, long amount) {}

    // What a cut does, or would do: who, which team gets charged, and the dead money by season.
    // Seasons that come to $0 are left out, so the list can be empty.
    public record CutResult(String player, String team, List<SeasonAmount> deadMoney, long total) {}

    public record PlayerAsset(String playerId, String fromTeam, String toTeam) {}

    // a future draft pick changing hands; trades with picks aren't supported yet
    public record PickAsset(int pickId, String fromTeam, String toTeam) {}

    public record Trade(LocalDate date, List<PlayerAsset> players, List<PickAsset> picks) {}

    // "2026 or 2027", for messages about MOVE_SEASONS
    public static String moveSeasonsText() {
        return MOVE_SEASONS.get(0) + " or " + MOVE_SEASONS.get(1);
    }

    // Works out the year-by-year numbers without touching the database. The Sign form uses this
    // for its live preview and sign() uses it to write the rows, so the two always agree.
    // Any leftover dollars from the division go on the last year, so the years add up exactly.
    public static List<SigningYear> preview(Signing s) throws Rejected {
        if (s.years() < 1 || s.years() > MAX_YEARS) {
            throw new Rejected("Contract length has to be 1 to " + MAX_YEARS + " years.");
        }
        if (s.totalValue() <= 0) {
            throw new Rejected("Total value has to be more than $0.");
        }
        if (s.signingBonus() < 0 || s.signingBonus() > s.totalValue()) {
            throw new Rejected("The signing bonus can't be more than the total value.");
        }
        if (s.guaranteed() < 0 || s.guaranteed() > s.totalValue()) {
            throw new Rejected("Guaranteed money can't be more than the total value.");
        }
        if (!MOVE_SEASONS.contains(s.firstSeason())) {
            throw new Rejected("New contracts start in " + moveSeasonsText() + ".");
        }
        if (!CONTRACT_TYPES.contains(s.contractType())) {
            throw new Rejected("Pick a contract type from the list.");
        }

        int years = s.years();
        int prorationYears = Math.min(years, MAX_PRORATION_YEARS);
        long baseTotal = s.totalValue() - s.signingBonus();
        long guaranteedLeft = Math.max(s.guaranteed() - s.signingBonus(), 0);

        List<SigningYear> out = new ArrayList<>();
        for (int i = 0; i < years; i++) {
            long proration = 0;
            if (i < prorationYears) {
                proration = s.signingBonus() / prorationYears;
                if (i == prorationYears - 1) proration += s.signingBonus() % prorationYears;
            }
            long base = baseTotal / years;
            if (i == years - 1) base += baseTotal % years;
            if (base < 0) throw new IllegalStateException("Base salary came out negative");

            // guarantees go to the earliest years first, after the bonus has covered its share
            long guaranteedSalary = Math.min(base, guaranteedLeft);
            guaranteedLeft -= guaranteedSalary;

            out.add(new SigningYear(s.firstSeason() + i, base, proration, guaranteedSalary,
                                    base + proration));
        }
        return out;
    }

    // Signs a player to a new contract and returns its contract_id. If he already has an active
    // contract, the one_active_contract rule in the database refuses the insert. We let that
    // error through on purpose instead of checking first, so the database stays the one rule.
    public static int sign(Connection c, Signing s) throws SQLException, Rejected {
        List<SigningYear> years = preview(s);

        // lock the player so two admins can't sign him at the same moment
        String locked = Sql.one(c, "SELECT full_name FROM player WHERE player_id = ? FOR UPDATE",
                rs -> rs.getString(1), s.playerId());
        if (locked == null) throw new Rejected("That player doesn't exist anymore.");

        long apy = (s.totalValue() + s.years() / 2) / s.years();
        int contractId = Sql.one(c, """
                INSERT INTO contract (player_id, team_id, year_signed, years, total_value, apy,
                                      guaranteed, contract_type, status, is_active)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'Active', true)
                RETURNING contract_id
                """, rs -> rs.getInt(1), s.playerId(), s.teamId(), s.firstSeason(), s.years(),
                s.totalValue(), apy, s.guaranteed(), s.contractType());

        for (SigningYear y : years) {
            Sql.update(c, """
                    INSERT INTO contract_year (contract_id, season, team_id, base_salary, prorated_bonus,
                                               guaranteed_salary, cap_number)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, contractId, y.season(), s.teamId(), y.baseSalary(), y.proratedBonus(),
                    y.guaranteedSalary(), y.capNumber());
        }

        // he goes on the roster for the first season of the deal
        addToRoster(c, s.firstSeason(), s.teamId(), s.playerId());
        return contractId;
    }

    // Puts a player on a team's roster for a season, unless he's already there.
    private static void addToRoster(Connection c, int season, String team, String playerId)
            throws SQLException {
        Sql.update(c, """
                INSERT INTO roster_spot (season, team_id, player_id, position, status)
                SELECT ?, ?, player_id, position, 'ACT' FROM player WHERE player_id = ?
                ON CONFLICT DO NOTHING
                """, season, team, playerId);
    }

    // Records a trade and returns its trade_id. For each player the old team keeps the rest of
    // the signing bonus as dead money, and his remaining years move to the new team without it.
    //
    // The assets are checked and applied one at a time after the trade row exists, so a bad
    // second player leaves the first one half done. That's fine because the caller's
    // transaction rolls all of it back.
    public static int trade(Connection c, Trade t) throws SQLException, Rejected {
        checkTrade(c, t);
        int season = t.date().getYear();

        int tradeId = Sql.one(c, "INSERT INTO trade (trade_date) VALUES (?) RETURNING trade_id",
                rs -> rs.getInt(1), t.date());

        for (Map.Entry<String, String> team : roles(t.players()).entrySet()) {
            Sql.update(c, "INSERT INTO trade_team (trade_id, team_id, role) VALUES (?, ?, ?)",
                    tradeId, team.getKey(), team.getValue());
        }

        for (PlayerAsset asset : t.players()) {
            movePlayer(c, tradeId, season, asset);
        }
        return tradeId;
    }

    // everything about a trade that can be checked from the request alone
    private static void checkTrade(Connection c, Trade t) throws SQLException, Rejected {
        if (t.players().isEmpty() && t.picks().isEmpty()) {
            throw new Rejected("Add at least one player or pick.");
        }
        if (!t.picks().isEmpty()) {
            throw new Rejected("Draft picks can't be traded in the app yet.");
        }
        Set<String> players = new HashSet<>();
        Set<String> teams = new HashSet<>();
        for (PlayerAsset a : t.players()) {
            if (a.fromTeam().equals(a.toTeam())) {
                throw new Rejected("A player can't be traded to the team he's already on.");
            }
            if (!players.add(a.playerId())) {
                throw new Rejected(playerName(c, a.playerId()) + " is in the trade twice.");
            }
            teams.add(a.fromTeam());
            teams.add(a.toTeam());
        }
        if (teams.size() < 2) {
            throw new Rejected("A trade needs at least two teams.");
        }
        if (!MOVE_SEASONS.contains(t.date().getYear())) {
            throw new Rejected("Trades have to be dated in " + moveSeasonsText() + ".");
        }
    }

    // Each team's part in the trade, in the order the teams first show up: giving if it only
    // sends, receiving if it only gets, both if it does some of each.
    private static Map<String, String> roles(List<PlayerAsset> assets) {
        Map<String, String> roles = new LinkedHashMap<>();
        for (PlayerAsset a : assets) {
            roles.merge(a.fromTeam(), "giving", CapMoves::combine);
            roles.merge(a.toTeam(), "receiving", CapMoves::combine);
        }
        return roles;
    }

    private static String combine(String had, String now) {
        return had.equals(now) ? had : "both";
    }

    // What one player in a trade does to each side's cap this season: his cap hit with the team
    // sending him, the rest of his signing bonus that the team keeps as dead money, and his cap
    // hit on the new team, which no longer carries any bonus.
    public record TradeCost(String playerId, String player, String fromTeam, String toTeam,
                            long capNumber, long deadMoney, long newCapNumber) {}

    // How a trade would change each team's cap this season, without locking or changing anything.
    // The Trade screen shows this while the deal is being put together. It runs the same checks
    // as trade(), so a deal it accepts only fails if someone else moves a player in the meantime.
    public static List<TradeCost> previewTrade(Connection c, Trade t) throws SQLException, Rejected {
        checkTrade(c, t);
        int season = t.date().getYear();
        List<TradeCost> costs = new ArrayList<>();
        for (PlayerAsset a : t.players()) {
            costs.add(planTradeAsset(c, season, a, false).cost());
        }
        return List.copyOf(costs);
    }

    private record Held(int contractId, String name) {}

    private record SeasonHeld(String team, long capNumber, long proratedBonus) {}

    private record PlannedAsset(int contractId, TradeCost cost) {}

    // The checks and the numbers for one player, shared by the preview and the real trade. With
    // lock on, his contract and its years are held until the transaction ends.
    private static PlannedAsset planTradeAsset(Connection c, int season, PlayerAsset a, boolean lock)
            throws SQLException, Rejected {
        Held held = Sql.one(c, """
                SELECT c.contract_id, p.full_name
                FROM contract c JOIN player p USING (player_id)
                WHERE c.player_id = ? AND c.is_active AND NOT c.is_synthetic
                """ + (lock ? "FOR UPDATE OF c" : ""),
                rs -> new Held(rs.getInt(1), rs.getString(2)), a.playerId());
        if (held == null) {
            throw new Rejected(playerName(c, a.playerId())
                               + " has no active contract, so there's nothing to trade.");
        }
        int contractId = held.contractId();
        String name = held.name();

        // only the team that holds his contract for the season can send him anywhere
        SeasonHeld now = Sql.one(c, """
                SELECT team_id, COALESCE(cap_number, 0), COALESCE(prorated_bonus, 0)
                FROM contract_year WHERE contract_id = ? AND season = ?
                """ + (lock ? "FOR UPDATE" : ""),
                rs -> new SeasonHeld(rs.getString(1), rs.getLong(2), rs.getLong(3)), contractId, season);
        if (now == null) throw new Rejected(name + " has no contract year in " + season + ".");
        if (!now.team().equals(a.fromTeam())) {
            throw new Rejected(a.fromTeam() + " doesn't hold " + name + "'s contract ("
                               + now.team() + " does).");
        }

        // the bonus was already paid by the old team, so whatever hasn't counted yet counts now
        long unpaidBonus = Sql.one(c,
                "SELECT COALESCE(SUM(prorated_bonus), 0) FROM contract_year WHERE contract_id = ? AND season >= ?",
                rs -> rs.getLong(1), contractId, season);
        // same as the GREATEST in movePlayer's UPDATE
        long newCapNumber = Math.max(now.capNumber() - now.proratedBonus(), 0);
        return new PlannedAsset(contractId, new TradeCost(a.playerId(), name, a.fromTeam(), a.toTeam(),
                now.capNumber(), unpaidBonus, newCapNumber));
    }

    private static void movePlayer(Connection c, int tradeId, int season, PlayerAsset a)
            throws SQLException, Rejected {
        PlannedAsset planned = planTradeAsset(c, season, a, true);
        int contractId = planned.contractId();
        long unpaidBonus = planned.cost().deadMoney();

        Sql.update(c, """
                INSERT INTO trade_asset (trade_id, from_team_id, to_team_id, asset_type, player_id)
                VALUES (?, ?, ?, 'player', ?)
                """, tradeId, a.fromTeam(), a.toTeam(), a.playerId());

        // the old team keeps the bonus it already paid
        if (unpaidBonus > 0) {
            Sql.update(c, """
                    INSERT INTO dead_money (contract_id, season, team_id, amount, reason)
                    VALUES (?, ?, ?, ?, 'trade')
                    """, contractId, season, a.fromTeam(), unpaidBonus);
        }

        // GREATEST covers the few OverTheCap rows, like option placeholders, whose cap number is
        // smaller than the proration in them
        Sql.update(c, """
                UPDATE contract_year
                SET team_id = ?,
                    cap_number = GREATEST(cap_number - COALESCE(prorated_bonus, 0), 0),
                    prorated_bonus = CASE WHEN prorated_bonus IS NULL THEN NULL ELSE 0 END
                WHERE contract_id = ? AND season >= ?
                """, a.toTeam(), contractId, season);

        // he joins the new roster; the old team's spot stays, since he was on both that season
        addToRoster(c, season, a.toTeam(), a.playerId());
    }

    // for error messages; falls back to the id if there's no such player
    private static String playerName(Connection c, String playerId) throws SQLException {
        String name = Sql.one(c, "SELECT full_name FROM player WHERE player_id = ?",
                rs -> rs.getString(1), playerId);
        return name == null ? playerId : name;
    }

    // What cutting him would cost, without locking or changing anything. The Cut form shows this
    // before the button is pressed, and it runs the same checks and math as cut().
    public static CutResult previewCut(Connection c, int contractId, int season, boolean postJune1)
            throws SQLException, Rejected {
        return planCut(c, contractId, season, postJune1, false);
    }

    // Cuts a player from this season on. His remaining proration and guarantees become dead
    // money, the years from here on are deleted and the contract is closed.
    public static CutResult cut(Connection c, int contractId, int season, boolean postJune1)
            throws SQLException, Rejected {
        CutResult result = planCut(c, contractId, season, postJune1, true);

        for (SeasonAmount d : result.deadMoney()) {
            Sql.update(c, "INSERT INTO dead_money (contract_id, season, team_id, amount, reason) VALUES (?, ?, ?, ?, ?)",
                    contractId, d.season(), result.team(), d.amount(),
                    postJune1 ? "cut_post_june1" : "cut_pre_june1");
        }
        Sql.update(c, "DELETE FROM contract_year WHERE contract_id = ? AND season >= ?", contractId, season);
        Sql.update(c, "UPDATE contract SET is_active = false, status = ? WHERE contract_id = ?",
                postJune1 ? "June 1 Terminated" : "Terminated", contractId);
        return result;
    }

    // the most of a season's base salary that a restructure can turn into bonus
    public static long mostConvertible(long baseSalary) {
        return Math.max(baseSalary - MIN_BASE_AFTER_RESTRUCTURE, 0);
    }

    // Refuses an amount that can't come out of this season's base salary. restructure() uses it, and
    // so does a scenario, which only plans one.
    public static void checkRestructureAmount(long baseSalary, int season, long amount) throws Rejected {
        if (amount <= 0) {
            throw new Rejected("The amount has to be more than $0.");
        }
        if (amount > mostConvertible(baseSalary)) {
            throw new Rejected("That leaves him under " + Money.format(MIN_BASE_AFTER_RESTRUCTURE)
                    + " of base salary in " + season + ". The most you can convert is "
                    + Money.format(mostConvertible(baseSalary)) + ".");
        }
    }

    // How a restructure would change each season's cap number, without locking or changing anything.
    public static List<SeasonAmount> previewRestructure(Connection c, int contractId, int season, long amount)
            throws SQLException, Rejected {
        return planRestructure(c, contractId, season, amount, false);
    }

    // Turns base salary into signing bonus, which spreads its cap hit over up to five years
    // starting with this one. Returns the change to each season's cap number.
    public static List<SeasonAmount> restructure(Connection c, int contractId, int season, long amount)
            throws SQLException, Rejected {
        List<SeasonAmount> changes = planRestructure(c, contractId, season, amount, true);

        // The converted salary is paid as bonus now, so it also comes off the guarantee.
        // Otherwise a later cut would count the same money twice.
        Sql.update(c, """
                UPDATE contract_year
                SET base_salary = base_salary - ?, cap_number = cap_number - ?,
                    guaranteed_salary = CASE WHEN guaranteed_salary IS NULL THEN NULL
                                             ELSE GREATEST(guaranteed_salary - ?, 0) END
                WHERE contract_id = ? AND season = ?
                """, amount, amount, amount, contractId, season);

        for (SeasonAmount change : changes) {
            // in the first season the change is net of the salary that came out
            long bonus = change.season() == season ? change.amount() + amount : change.amount();
            Sql.update(c, """
                    UPDATE contract_year
                    SET prorated_bonus = COALESCE(prorated_bonus, 0) + ?, cap_number = cap_number + ?
                    WHERE contract_id = ? AND season = ?
                    """, bonus, bonus, contractId, change.season());
        }
        return changes;
    }

    private record SeasonPay(int season, long baseSalary) {}

    // The checks and the spread for a restructure, shared by the preview and the real thing.
    private static List<SeasonAmount> planRestructure(Connection c, int contractId, int season, long amount,
                                                      boolean lock) throws SQLException, Rejected {
        activeContract(c, contractId, lock, "restructured");

        List<SeasonPay> years = Sql.list(c,
                "SELECT season, base_salary FROM contract_year WHERE contract_id = ? AND season >= ? "
                + "ORDER BY season " + (lock ? "FOR UPDATE" : ""),
                rs -> new SeasonPay(rs.getInt(1), rs.getLong(2)), contractId, season);
        if (years.isEmpty() || years.get(0).season() != season) {
            throw new Rejected("He has no contract year in " + season + ".");
        }
        checkRestructureAmount(years.get(0).baseSalary(), season, amount);

        int n = Math.min(MAX_PRORATION_YEARS, years.size());
        List<SeasonAmount> changes = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long change = amount / n;
            // the first season takes the leftover dollars, and loses the salary being converted
            if (i == 0) change += amount % n - amount;
            changes.add(new SeasonAmount(years.get(i).season(), change));
        }
        return List.copyOf(changes);
    }

    private record Owed(int season, String team, long amount) {}

    // The checks and the dead money math for a cut. With lock on, the contract and its remaining
    // years are held until the transaction ends.
    //
    // Before June 1, everything still owed (proration not yet counted, plus guarantees) hits
    // this season. After June 1, only this season's share does and the rest moves to next season.
    private static CutResult planCut(Connection c, int contractId, int season, boolean postJune1,
                                     boolean lock) throws SQLException, Rejected {
        String player = activeContract(c, contractId, lock, "cut");

        List<Owed> years = Sql.list(c, """
                SELECT season, team_id, COALESCE(prorated_bonus, 0) + COALESCE(guaranteed_salary, 0)
                FROM contract_year WHERE contract_id = ? AND season >= ? ORDER BY season
                """ + (lock ? "FOR UPDATE" : ""),
                rs -> new Owed(rs.getInt(1), rs.getString(2), rs.getLong(3)), contractId, season);
        if (years.isEmpty()) {
            throw new Rejected("He has no contract years from " + season
                               + " on, so there's nothing to cut.");
        }
        // whoever holds him in the first remaining year pays, even after a trade
        String team = years.get(0).team();
        long total = years.stream().mapToLong(Owed::amount).sum();
        long thisSeason = years.stream().filter(y -> y.season() == season).mapToLong(Owed::amount).sum();

        List<SeasonAmount> dead = new ArrayList<>();
        if (postJune1) {
            addCharge(dead, season, thisSeason);
            addCharge(dead, season + 1, total - thisSeason);
        } else {
            addCharge(dead, season, total);
        }
        return new CutResult(player, team, List.copyOf(dead), total);
    }

    // dead_money doesn't allow $0 rows
    private static void addCharge(List<SeasonAmount> charges, int season, long amount) {
        if (amount > 0) charges.add(new SeasonAmount(season, amount));
    }

    private record ContractState(boolean active, boolean synthetic, String player) {}

    // Makes sure a contract is a real, active one and returns the player's name. The verb only
    // goes into the error message.
    private static String activeContract(Connection c, int contractId, boolean lock, String verb)
            throws SQLException, Rejected {
        ContractState state = Sql.one(c, """
                SELECT c.is_active, c.is_synthetic, p.full_name
                FROM contract c JOIN player p USING (player_id)
                WHERE c.contract_id = ?
                """ + (lock ? "FOR UPDATE OF c" : ""),
                rs -> new ContractState(rs.getBoolean(1), rs.getBoolean(2), rs.getString(3)), contractId);
        if (state == null) throw new Rejected("That contract doesn't exist.");
        if (state.synthetic()) {
            throw new Rejected("That's a test contract and can't be " + verb + ".");
        }
        if (!state.active()) {
            throw new Rejected("That contract isn't active. It was already cut or has expired.");
        }
        return state.player();
    }
}
