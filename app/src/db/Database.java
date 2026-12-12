package db;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;

// Reads db.properties and opens connections to Postgres.
//
// There's no connection pool on purpose. Every task opens its own connection and closes it when
// it's done, so if Postgres restarts while the app is open, the next click just works again.
public final class Database {

    private static Database current;

    private final String url;
    private final Properties props = new Properties();

    private Database(String url, String user, String password, String timeout) {
        this.url = url;
        if (user != null) props.setProperty("user", user);
        if (password != null) props.setProperty("password", password);
        props.setProperty("ApplicationName", "nflcap-app");
        // anything slower than this gets cancelled and shows up as a normal error message
        props.setProperty("options", "-c statement_timeout=" + timeout);
        props.setProperty("connectTimeout", "5");
    }

    // Looks for app/db.properties, then db.properties in the current folder. Environment variables
    // win over the file, which is handy for pointing the app at a different database for a test.
    public static Database load() {
        Properties file = new Properties();
        for (Path p : List.of(Path.of("app", "db.properties"), Path.of("db.properties"))) {
            if (Files.isRegularFile(p)) {
                try (Reader r = Files.newBufferedReader(p)) {
                    file.load(r);
                } catch (IOException e) {
                    throw new IllegalStateException("Couldn't read " + p + ": " + e.getMessage());
                }
                break;
            }
        }
        String url = pick("NFLCAP_URL", file, "url");
        if (url == null) {
            throw new IllegalStateException(
                "No database settings found. Copy app/db.properties.example to app/db.properties, "
                + "fill it in, and start the app from the repo root.");
        }
        String timeout = System.getenv().getOrDefault("NFLCAP_TIMEOUT", "30s");
        current = new Database(url, pick("NFLCAP_USER", file, "user"),
                               pick("NFLCAP_PASSWORD", file, "password"), timeout);
        return current;
    }

    private static String pick(String env, Properties file, String key) {
        String v = System.getenv(env);
        if (v == null || v.isBlank()) v = file.getProperty(key);
        return v == null || v.isBlank() ? null : v.trim();
    }

    public static Database get() {
        if (current == null) throw new IllegalStateException("Database.load() hasn't been called");
        return current;
    }

    public Connection open() throws SQLException {
        return DriverManager.getConnection(url, props);
    }

    public void ping() throws SQLException {
        try (Connection c = open(); Statement s = c.createStatement()) {
            s.execute("SELECT 1");
        }
    }

    // the database name from the url, for the status bar and error messages
    public String name() {
        String rest = url.substring(url.lastIndexOf('/') + 1);
        int q = rest.indexOf('?');
        return q < 0 ? rest : rest.substring(0, q);
    }
}
