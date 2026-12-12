package dao;

import java.sql.SQLException;
import java.util.List;
import db.Sql;

// Teams and seasons. Neither changes while the app is running, so both are loaded once and kept.
public final class TeamDao {

    public record Team(String id, String fullName, String color) {
        @Override
        public String toString() {
            return fullName + " (" + id + ")";
        }
    }

    private static List<Team> teams;
    private static List<Integer> capSeasons;

    private TeamDao() {}

    public static synchronized List<Team> all() throws SQLException {
        if (teams == null) {
            teams = List.copyOf(Sql.list("SELECT team_id, full_name, primary_color FROM team ORDER BY full_name",
                    rs -> new Team(rs.getString(1), rs.getString(2), rs.getString(3))));
        }
        return teams;
    }

    // seasons we have a salary cap for (2011-2028), which are the only ones a cap sheet makes sense for
    public static synchronized List<Integer> capSeasons() throws SQLException {
        if (capSeasons == null) {
            capSeasons = List.copyOf(Sql.list("SELECT season FROM season WHERE salary_cap IS NOT NULL ORDER BY season",
                    rs -> rs.getInt(1)));
        }
        return capSeasons;
    }
}
