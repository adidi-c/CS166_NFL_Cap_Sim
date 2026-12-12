package ui;

import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Font;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.UIManager;
import db.DbErrors;

// Shared dialogs, status messages and background tasks, so every screen gives feedback the same way.
public final class Ui {

    static final Color OK_GREEN = new Color(0x1E7B34);
    static final Color ERROR_RED = new Color(0xB3261E);

    private static JLabel status;
    private static Timer clearTimer;

    private Ui() {}

    static void attachStatus(JLabel label) {
        status = label;
        clearTimer = new Timer(8000, e -> status.setText(" "));
        clearTimer.setRepeats(false);
    }

    // a success message in the status bar; it clears itself after a few seconds
    public static void ok(String msg) {
        setStatus(msg, OK_GREEN, true);
    }

    // a neutral note in the status bar, e.g. "showing the first 500 matches"
    public static void note(String msg) {
        setStatus(msg, null, false);
    }

    private static void setStatus(String msg, Color color, boolean clear) {
        if (status == null) return;
        status.setForeground(color == null ? UIManager.getColor("Label.foreground") : color);
        status.setText(msg);
        if (clear) clearTimer.restart(); else clearTimer.stop();
    }

    // an error dialog with the readable message, and the SQLSTATE in small print underneath
    public static void error(Component parent, Throwable t) {
        String msg = DbErrors.message(t);
        String detail = DbErrors.detail(t);
        if (DbErrors.isUnexpected(t)) {
            // worth seeing in the terminal; rule and constraint errors are just normal use
            t.printStackTrace();
        }
        setStatus(msg, ERROR_RED, true);

        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.add(new JLabel("<html><body style='width:360px'>" + escape(msg) + "</body></html>"));
        if (!detail.isEmpty()) {
            JLabel small = new JLabel("<html><body style='width:360px'>" + escape(detail) + "</body></html>");
            small.setFont(small.getFont().deriveFont(Font.PLAIN, small.getFont().getSize2D() - 2f));
            small.setForeground(Color.GRAY);
            small.setBorder(BorderFactory.createEmptyBorder(8, 0, 0, 0));
            body.add(small);
        }
        JOptionPane.showMessageDialog(parent, body, "Couldn't do that", JOptionPane.ERROR_MESSAGE);
    }

    public static void info(Component parent, String msg) {
        JOptionPane.showMessageDialog(parent, msg, "NFL Cap Manager", JOptionPane.INFORMATION_MESSAGE);
    }

    // Yes/No with No as the default, so a stray Enter doesn't delete anything
    public static boolean confirm(Component parent, String msg) {
        Object[] options = {"Yes", "No"};
        int pick = JOptionPane.showOptionDialog(parent, msg, "Are you sure?", JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        return pick == 0;
    }

    // Runs database work off the UI thread so the window never freezes. onDone runs back on the
    // UI thread with the result; any failure goes to error() instead.
    public static <T> void background(Component busy, Callable<T> task, Consumer<T> onDone) {
        background(busy, task, onDone, () -> { });
    }

    // Same, and onFailed runs on the UI thread after the error has been shown. For screens that
    // disabled something while they waited.
    public static <T> void background(Component busy, Callable<T> task, Consumer<T> onDone,
                                      Runnable onFailed) {
        Component root = busy == null ? null : SwingUtilities.getRoot(busy);
        Component target = root != null ? root : busy;
        if (target != null) target.setCursor(Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR));
        new SwingWorker<T, Void>() {
            @Override
            protected T doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                if (target != null) target.setCursor(Cursor.getDefaultCursor());
                T result;
                try {
                    result = get();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException e) {
                    error(busy, e.getCause());
                    onFailed.run();
                    return;
                }
                onDone.accept(result);
            }
        }.execute();
    }

    // "1 match", "3 matches"
    public static String count(int n, String one, String many) {
        return n + " " + (n == 1 ? one : many);
    }

    static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
