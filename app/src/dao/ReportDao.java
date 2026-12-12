package dao;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import core.App;
import core.Money;
import core.Rejected;
import db.Database;
import db.Sql;
import ui.ResultSetTableModel;

// Loads the report files in queries/ and runs them.
//
// Each file is plain SQL that also runs in psql. The comment lines at the top describe it (see
// queries/README.md), and its parameters use psql's variable syntax: :'team' for text and
// :season for numbers. Here we swap each one for a ? and bind the value with a PreparedStatement,
// so whatever the user types is never pasted into the SQL.
public final class ReportDao {

    public record Param(String name, String type, String defaultValue) {}

    public record Report(String file, String title, String question, String features,
                         List<Param> params, String sql) {
        // "q1_team_cap.sql" -> "Q1"
        public String number() {
            Matcher m = NUMBER.matcher(file);
            return m.find() ? "Q" + m.group(1) : file;
        }

        @Override
        public String toString() {
            return number() + " · " + (title == null ? file : title);
        }
    }

    public record Prepared(String sql, List<String> order) {}

    public record Result(ResultSetTableModel model, long millis) {}

    // the report number at the start of a file name: q1_team_cap.sql is report 1
    private static final Pattern NUMBER = Pattern.compile("^q(\\d+)");

    private static final Pattern HEADER = Pattern.compile("^--\\s*(title|question|features|param):\\s*(.*)$");

    private ReportDao() {}

    // the queries folder: next to where the app was started, or found from where the jar lives
    public static Path folder() throws Rejected {
        List<Path> tries = new ArrayList<>(List.of(Path.of("queries"), Path.of("..", "queries")));
        try {
            Path jar = Path.of(App.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            // app/target/nflcap.jar -> repo root
            if (jar.getParent() != null && jar.getParent().getParent() != null
                    && jar.getParent().getParent().getParent() != null) {
                tries.add(jar.getParent().getParent().getParent().resolve("queries"));
            }
        } catch (URISyntaxException | SecurityException ignored) {
            // fall back to the relative paths
        }
        for (Path p : tries) {
            if (Files.isDirectory(p)) return p;
        }
        throw new Rejected("Can't find the queries folder. Run the app from the repo root.");
    }

    public static List<Report> list() throws IOException, Rejected {
        List<Report> reports = new ArrayList<>();
        try (Stream<Path> files = Files.list(folder())) {
            for (Path p : files.filter(f -> f.getFileName().toString().matches("q\\d+.*\\.sql"))
                               .sorted((a, b) -> Integer.compare(number(a), number(b))).toList()) {
                reports.add(read(p));
            }
        }
        return reports;
    }

    private static int number(Path p) {
        Matcher m = NUMBER.matcher(p.getFileName().toString());
        return m.find() ? Integer.parseInt(m.group(1)) : Integer.MAX_VALUE;
    }

    static Report read(Path p) throws IOException {
        String text = Files.readString(p);
        String title = null, question = null, features = null;
        List<Param> params = new ArrayList<>();
        for (String line : text.split("\n")) {
            String l = line.strip();
            if (!l.startsWith("--")) break;
            Matcher m = HEADER.matcher(l);
            if (!m.matches()) continue;
            String value = m.group(2).strip();
            switch (m.group(1)) {
                case "title" -> title = value;
                case "question" -> question = value;
                case "features" -> features = value;
                case "param" -> {
                    String[] parts = value.split("\\s+", 3);
                    if (parts.length >= 2) {
                        params.add(new Param(parts[0], parts[1], parts.length == 3 ? parts[2] : ""));
                    }
                }
                default -> { }
            }
        }
        return new Report(p.getFileName().toString(), title, question, features, List.copyOf(params), text);
    }

    // Swaps :'name' and :name for ? and remembers the order. Comments, string literals, quoted
    // names and ::casts are left alone. A trailing semicolon is dropped (JDBC doesn't want it).
    public static Prepared prepare(Report r) {
        String s = r.sql();
        StringBuilder out = new StringBuilder();
        List<String> order = new ArrayList<>();
        int i = 0;
        while (i < s.length()) {
            char ch = s.charAt(i);
            char next = i + 1 < s.length() ? s.charAt(i + 1) : '\0';
            if (ch == '-' && next == '-') {
                int end = s.indexOf('\n', i);
                end = end < 0 ? s.length() : end;
                out.append(s, i, end);
                i = end;
            } else if (ch == '\'' || ch == '"') {
                int end = i + 1;
                while (end < s.length()) {
                    if (s.charAt(end) == ch) {
                        if (end + 1 < s.length() && s.charAt(end + 1) == ch) end += 2; // '' inside a string
                        else break;
                    } else {
                        end++;
                    }
                }
                end = Math.min(end + 1, s.length());
                out.append(s, i, end);
                i = end;
            } else if (ch == ':' && next == ':') {
                out.append("::");
                i += 2;
            } else if (ch == ':' && next == '\'') {
                int close = s.indexOf('\'', i + 2);
                if (close < 0) throw new IllegalArgumentException(r.file() + " has an unclosed :'name");
                order.add(s.substring(i + 2, close));
                out.append('?');
                i = close + 1;
            } else if (ch == ':' && (Character.isLetter(next) || next == '_')) {
                int end = i + 1;
                while (end < s.length() && (Character.isLetterOrDigit(s.charAt(end)) || s.charAt(end) == '_')) end++;
                order.add(s.substring(i + 1, end));
                out.append('?');
                i = end;
            } else {
                out.append(ch);
                i++;
            }
        }
        String sql = out.toString().strip();
        while (sql.endsWith(";")) sql = sql.substring(0, sql.length() - 1).strip();

        for (String name : order) {
            if (r.params().stream().noneMatch(p -> p.name().equals(name))) {
                throw new IllegalArgumentException(r.file() + " uses :" + name
                        + " but has no '-- param: " + name + "' line");
            }
        }
        return new Prepared(sql, order);
    }

    public static Result run(Report r, Map<String, String> values) throws SQLException, Rejected {
        Prepared p = prepare(r);
        // check every box first, even ones this query doesn't use, so bad input is always caught
        Map<String, Object> parsed = new HashMap<>();
        for (Param param : r.params()) {
            parsed.put(param.name(), parse(param, values.getOrDefault(param.name(), param.defaultValue())));
        }
        Object[] args = p.order().stream().map(parsed::get).toArray();
        try (Connection c = Database.get().open()) {
            // only the query is timed, not opening the connection
            long start = System.nanoTime();
            ResultSetTableModel model = Sql.query(c, p.sql(), ResultSetTableModel::of, args);
            return new Result(model, (System.nanoTime() - start) / 1_000_000);
        }
    }

    // turns the text in a box into the right Java type for its parameter
    private static Object parse(Param p, String raw) throws Rejected {
        String v = raw == null ? "" : raw.strip();
        if (v.isEmpty()) throw new Rejected(p.name() + " can't be empty.");
        try {
            return switch (p.type()) {
                case "int" -> Integer.parseInt(v);
                case "bigint" -> Money.parse(v);
                case "date" -> LocalDate.parse(v);
                default -> v;
            };
        } catch (NumberFormatException e) {
            throw new Rejected(p.name() + " has to be a whole number.");
        } catch (IllegalArgumentException | DateTimeException e) {
            throw new Rejected(p.name() + ": " + e.getMessage());
        }
    }
}
