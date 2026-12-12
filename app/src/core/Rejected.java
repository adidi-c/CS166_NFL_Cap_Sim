package core;

// Thrown when a rule or a check says no, as opposed to a database error. The message is written
// for the person using the app, so screens show it as it is.
public class Rejected extends Exception {
    public Rejected(String message) {
        super(message);
    }
}
