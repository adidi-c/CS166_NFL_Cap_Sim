package ui;

import java.awt.BorderLayout;
import javax.swing.BorderFactory;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.UIManager;
import core.Session;
import db.Database;

// The main window: one tab per part of the app, and a status bar along the bottom.
public class MainWindow extends JFrame {

    public MainWindow() {
        super("NFL Cap Manager - " + Session.user().label());

        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Cap Sheet", new CapSheetPanel());
        tabs.addTab("Players", new PlayersPanel());
        tabs.addTab("Transactions", new TransactionsPanel());
        tabs.addTab("Scenarios", new ScenarioPanel());
        tabs.addTab("Reports", new ReportsPanel());
        tabs.addTab("Users", new UsersPanel());

        JLabel message = new JLabel(" ");
        JLabel who = new JLabel(Session.user().label() + "  ·  " + Database.get().name());
        JPanel statusBar = new JPanel(new BorderLayout());
        statusBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, UIManager.getColor("Separator.foreground")),
                BorderFactory.createEmptyBorder(4, 10, 4, 10)));
        statusBar.add(message, BorderLayout.CENTER);
        statusBar.add(who, BorderLayout.EAST);
        Ui.attachStatus(message);

        JPanel content = new JPanel(new BorderLayout());
        content.add(tabs, BorderLayout.CENTER);
        content.add(statusBar, BorderLayout.SOUTH);
        setContentPane(content);

        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setSize(1280, 800);
        setLocationRelativeTo(null);
    }
}
