package core;

import com.formdev.flatlaf.FlatLightLaf;
import java.awt.BorderLayout;
import java.sql.SQLException;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import dao.UserDao;
import dao.UserDao.UserRow;
import db.Database;
import db.DbErrors;
import ui.MainWindow;

// Entry point: look and feel, database check, user picker, then the main window.
public class App {

    public static void main(String[] args) {
        FlatLightLaf.setup();
        UIManager.put("Component.arc", 8);
        UIManager.put("Button.arc", 8);
        UIManager.put("TextComponent.arc", 6);
        UIManager.put("Table.showHorizontalLines", true);
        SwingUtilities.invokeLater(App::start);
    }

    private static void start() {
        Database db;
        try {
            db = Database.load();
        } catch (IllegalStateException e) {
            JOptionPane.showMessageDialog(null, e.getMessage(), "NFL Cap Manager", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
            return;
        }

        // keep offering Retry until Postgres answers or the user gives up
        List<UserRow> users;
        while (true) {
            try {
                db.ping();
                users = UserDao.listForPicker();
                break;
            } catch (SQLException e) {
                Object[] options = {"Retry", "Quit"};
                int pick = JOptionPane.showOptionDialog(null,
                        DbErrors.message(e) + "\n\n" + DbErrors.detail(e),
                        "Can't start", JOptionPane.DEFAULT_OPTION, JOptionPane.ERROR_MESSAGE,
                        null, options, options[0]);
                if (pick != 0) {
                    System.exit(1);
                    return;
                }
            }
        }

        if (users.isEmpty()) {
            JOptionPane.showMessageDialog(null, "There are no users in the database. Rebuild it with "
                    + "scripts/rebuild.sh " + db.name() + ".", "NFL Cap Manager", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
            return;
        }

        UserRow user = pickUser(users);
        if (user == null) {
            System.exit(0);
            return;
        }
        Session.start(user);
        new MainWindow().setVisible(true);
    }

    // No passwords in this app (that's out of scope), so "logging in" is just picking who you are.
    private static UserRow pickUser(List<UserRow> users) {
        JComboBox<UserRow> box = new JComboBox<>(users.toArray(new UserRow[0]));
        box.setMaximumRowCount(15);
        JPanel panel = new JPanel(new BorderLayout(0, 8));
        JLabel hint = new JLabel("<html>Admins can record real signings, cuts and trades.<br>"
                                 + "Everyone can look things up and build scenarios.</html>");
        hint.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        panel.add(hint, BorderLayout.NORTH);
        panel.add(box, BorderLayout.CENTER);
        int ok = JOptionPane.showConfirmDialog(null, panel, "Who are you?",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        return ok == JOptionPane.OK_OPTION ? (UserRow) box.getSelectedItem() : null;
    }
}
