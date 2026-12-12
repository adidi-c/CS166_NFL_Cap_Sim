package db;

import java.net.ConnectException;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import core.Rejected;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

// Turns Postgres errors into messages a person can read.
//
// Constraint names come first, since they say exactly which rule was broken. If we don't have a
// message for that constraint, we fall back to one per kind of error (SQLSTATE).
public final class DbErrors {

    private static final Map<String, String> BY_CONSTRAINT = Map.ofEntries(
        Map.entry("one_active_contract",
                  "That player already has an active contract. Cut him or let it expire first."),
        Map.entry("player_pkey", "That id is already taken."),
        Map.entry("team_pkey", "That id is already taken."),
        Map.entry("app_user_username_key", "That username is taken."),
        Map.entry("app_user_email_key", "That email is already used by another user."),
        Map.entry("player_gsis_id_key", "Another player already has that id."),
        Map.entry("player_otc_id_key", "Another player already has that id."),
        Map.entry("player_pfr_id_key", "Another player already has that id."),
        Map.entry("scenario_move_pkey", "That contract already has a move in this scenario."),
        Map.entry("dead_money_pkey",
                  "Dead money is already recorded for that contract, season and team."),
        Map.entry("roster_spot_pkey", "That player is already on that roster for the season."),
        Map.entry("player_height_in_check", "Height has to be between 60 and 90 inches."),
        Map.entry("player_weight_lb_check", "Weight has to be between 140 and 420 lb."),
        Map.entry("player_birth_date_check", "Birth date has to be 1920 or later."),
        Map.entry("app_user_email_check", "That doesn't look like an email address."),
        Map.entry("ck_scenario_move_restructure_amount",
                  "A restructure needs an amount, and a cut can't have one."),
        Map.entry("scenario_move_converted_amount_check",
                  "The restructure amount has to be more than $0."),
        Map.entry("contract_year_cap_number_check", "That would make a cap number negative."),
        Map.entry("dead_money_contract_id_fkey",
                  "That contract has dead money on the books, so it can't be deleted."),
        Map.entry("scenario_move_contract_id_fkey",
                  "A saved scenario uses that contract, so it can't be deleted.")
    );

    // plain words for table names in "still used in ..." messages
    private static final Map<String, String> TABLE_WORDS = Map.ofEntries(
        Map.entry("contract", "contracts"),
        Map.entry("contract_year", "contract years"),
        Map.entry("roster_spot", "roster spots"),
        Map.entry("trade_asset", "trades"),
        Map.entry("trade_team", "trades"),
        Map.entry("draft_pick", "draft picks"),
        Map.entry("dead_money", "dead money records"),
        Map.entry("scenario", "saved scenarios"),
        Map.entry("scenario_move", "saved scenarios"),
        Map.entry("app_user", "users"),
        Map.entry("team", "teams"),
        Map.entry("player", "players"),
        Map.entry("season", "seasons")
    );

    private static final Pattern STILL_USED = Pattern.compile("referenced from table \"(\\w+)\"");
    private static final Pattern NOT_PRESENT = Pattern.compile("not present in table \"(\\w+)\"");

    private DbErrors() {}

    public static String message(Throwable t) {
        t = unwrap(t);
        if (t instanceof Rejected
                || t instanceof IllegalArgumentException
                || t instanceof IllegalStateException) {
            return t.getMessage();
        }
        if (!(t instanceof SQLException e)) {
            return "Something went wrong: " + t;
        }

        String state = e.getSQLState() == null ? "" : e.getSQLState();
        ServerErrorMessage server = e instanceof PSQLException p ? p.getServerErrorMessage() : null;
        String constraint = server == null ? null : server.getConstraint();

        if (constraint != null && BY_CONSTRAINT.containsKey(constraint)) {
            return BY_CONSTRAINT.get(constraint);
        }

        String detail = server == null || server.getDetail() == null ? "" : server.getDetail();
        switch (state) {
            case "23505":
                return "That already exists.";
            case "23503": {
                Matcher m = STILL_USED.matcher(detail);
                if (m.find()) return "Can't delete it: it's still used in " + words(m.group(1)) + ".";
                m = NOT_PRESENT.matcher(detail);
                if (m.find()) return "That refers to a " + m.group(1).replace('_', ' ')
                                     + " that doesn't exist.";
                return "That refers to something that doesn't exist.";
            }
            case "23514":
                return "That value isn't allowed.";
            case "23P01":
                return "That clashes with an existing row.";
            case "23502": {
                String column = server == null ? null : server.getColumn();
                return (column == null ? "A value" : column.replace('_', ' ')) + " is required.";
            }
            case "57014":
                return "The query took too long and was stopped.";
            case "28P01":
            case "28000":
                return "Can't log in to the database. Check the user and password in app/db.properties.";
            case "3D000":
                return "That database doesn't exist yet. Run scripts/rebuild.sh " + dbName() + " first.";
            default:
                break;
        }
        if (state.startsWith("08") || hasCause(e, ConnectException.class)) {
            return "Can't reach the database. Is PostgreSQL running?";
        }
        return "Something went wrong talking to the database.";
    }

    // the small print under the message: the SQLSTATE and constraint, never a stack trace
    public static String detail(Throwable t) {
        t = unwrap(t);
        if (!(t instanceof SQLException e)) return "";
        StringBuilder sb = new StringBuilder("SQLSTATE ").append(e.getSQLState());
        if (e instanceof PSQLException p && p.getServerErrorMessage() != null) {
            ServerErrorMessage m = p.getServerErrorMessage();
            if (m.getConstraint() != null) sb.append(" · ").append(m.getConstraint());
            if (m.getDetail() != null) sb.append(" · ").append(m.getDetail());
        }
        return sb.toString();
    }

    // false for the errors people cause in normal use: a rule said no, bad input, or a
    // constraint rejected the row. Everything else is probably a bug or an outage.
    public static boolean isUnexpected(Throwable t) {
        t = unwrap(t);
        if (t instanceof Rejected || t instanceof IllegalArgumentException) return false;
        if (t instanceof SQLException e && e.getSQLState() != null) {
            String s = e.getSQLState();
            return !(s.startsWith("23") || s.startsWith("08") || s.startsWith("28")
                     || s.equals("57014") || s.equals("3D000"));
        }
        return true;
    }

    // digs the real error out of whatever a background task wrapped it in
    private static Throwable unwrap(Throwable t) {
        while (isWrapper(t) && t.getCause() != null) {
            t = t.getCause();
        }
        return t;
    }

    // ExecutionException and plain RuntimeExceptions just carry another error. IllegalArgument-
    // and IllegalStateException are runtime exceptions too, but their own message is the one to show.
    private static boolean isWrapper(Throwable t) {
        if (t instanceof ExecutionException) return true;
        return t instanceof RuntimeException
               && !(t instanceof IllegalArgumentException)
               && !(t instanceof IllegalStateException);
    }

    private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (type.isInstance(c)) return true;
        }
        return false;
    }

    private static String words(String table) {
        return TABLE_WORDS.getOrDefault(table, table.replace('_', ' '));
    }

    private static String dbName() {
        try {
            return Database.get().name();
        } catch (IllegalStateException e) {
            return "<dbname>";
        }
    }
}
