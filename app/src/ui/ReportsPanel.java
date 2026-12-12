package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import dao.ReportDao;
import dao.ReportDao.Param;
import dao.ReportDao.Report;
import dao.TeamDao;

// Reports tab: lists the query files in queries/, builds an input box for each parameter, and
// shows the result. "Show SQL" opens the file itself, so you can see exactly what ran.
public class ReportsPanel extends JPanel {

    private final DefaultListModel<Report> reports = new DefaultListModel<>();
    private final JList<Report> list = new JList<>(reports);
    private final JLabel question = new JLabel(" ");
    private final JLabel features = new JLabel(" ");
    private final JPanel paramForm = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
    private final JButton run = new JButton("Run");
    private final JButton showSql = new JButton("Show SQL");
    private final JTable table = new JTable();
    private final JLabel footer = new JLabel(" ");

    // reads the current value of each parameter box
    private final Map<String, Supplier<String>> inputs = new LinkedHashMap<>();
    // remembers what was typed per report, so switching back and forth keeps it
    private final Map<String, Map<String, String>> typed = new HashMap<>();

    public ReportsPanel() {
        super(new BorderLayout(10, 0));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        JScrollPane listScroll = new JScrollPane(list);
        listScroll.setPreferredSize(new Dimension(260, 0));
        JPanel left = new JPanel(new BorderLayout(0, 6));
        JButton reload = new JButton("Reload files");
        reload.setToolTipText("Pick up changes to the files in queries/ without restarting");
        left.add(listScroll, BorderLayout.CENTER);
        left.add(reload, BorderLayout.SOUTH);
        add(left, BorderLayout.WEST);

        question.setFont(question.getFont().deriveFont(Font.BOLD, question.getFont().getSize2D() + 1f));
        features.setForeground(Color.GRAY);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        buttons.add(run);
        buttons.add(showSql);

        JPanel head = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.anchor = GridBagConstraints.WEST;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1;
        g.insets = new Insets(0, 0, 6, 0);
        head.add(question, g);
        head.add(features, g);
        head.add(paramForm, g);
        head.add(buttons, g);

        JPanel right = new JPanel(new BorderLayout(0, 6));
        right.add(head, BorderLayout.NORTH);
        right.add(new JScrollPane(table), BorderLayout.CENTER);
        right.add(footer, BorderLayout.SOUTH);
        add(right, BorderLayout.CENTER);

        list.addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showReport(list.getSelectedValue());
        });
        run.addActionListener(e -> runSelected());
        showSql.addActionListener(e -> showSql());
        reload.addActionListener(e -> loadList());
        run.setEnabled(false);
        showSql.setEnabled(false);
        loadList();
    }

    private void loadList() {
        Report was = list.getSelectedValue();
        rememberTyped();
        Ui.background(this, ReportDao::list, found -> {
            reports.clear();
            found.forEach(reports::addElement);
            int keep = 0;
            for (int i = 0; was != null && i < found.size(); i++) {
                if (found.get(i).file().equals(was.file())) keep = i;
            }
            if (!found.isEmpty()) list.setSelectedIndex(keep);
        });
    }

    private void showReport(Report r) {
        rememberTyped();
        paramForm.removeAll();
        inputs.clear();
        ResultSetTableModel.install(table, ResultSetTableModel.empty());
        footer.setText(" ");
        if (r == null) {
            question.setText(" ");
            features.setText(" ");
            run.setEnabled(false);
            showSql.setEnabled(false);
            return;
        }
        question.setText(html(r.question() == null ? r.file() : r.question()));
        features.setText(r.features() == null ? " " : html("SQL: " + r.features()));
        Map<String, String> before = typed.getOrDefault(r.file(), Map.of());
        for (Param p : r.params()) {
            String value = before.getOrDefault(p.name(), p.defaultValue());
            paramForm.add(new JLabel(p.name()));
            paramForm.add(input(p, value));
        }
        run.setEnabled(true);
        showSql.setEnabled(true);
        paramForm.revalidate();
        paramForm.repaint();
    }

    // team parameters get a team dropdown; everything else is a text box
    private JComponent input(Param p, String value) {
        if (p.type().equals("text") && p.name().startsWith("team")) {
            try {
                TeamCombo box = new TeamCombo(TeamDao.all(), false);
                box.select(value);
                inputs.put(p.name(), box::selectedId);
                return box;
            } catch (SQLException e) {
                // no team list, so fall through to a plain text box
            }
        }
        JTextField field = new JTextField(value, p.type().equals("text") ? 8 : 6);
        field.addActionListener(e -> runSelected());
        inputs.put(p.name(), field::getText);
        return field;
    }

    private void rememberTyped() {
        Report r = list.getSelectedValue();
        if (r == null || inputs.isEmpty()) return;
        typed.put(r.file(), typedValues());
    }

    // what's in each parameter box right now
    private Map<String, String> typedValues() {
        Map<String, String> values = new HashMap<>();
        inputs.forEach((k, v) -> values.put(k, v.get()));
        return values;
    }

    private void runSelected() {
        Report r = list.getSelectedValue();
        if (r == null) return;
        Map<String, String> values = typedValues();
        footer.setText(" ");
        Ui.background(this, () -> ReportDao.run(r, values), result -> {
            ResultSetTableModel.install(table, result.model());
            int n = result.model().getRowCount();
            footer.setText(Ui.count(n, "row", "rows") + "  ·  " + result.millis() + " ms");
        });
    }

    private void showSql() {
        Report r = list.getSelectedValue();
        if (r == null) return;
        JTextArea text = new JTextArea(r.sql(), 24, 90);
        text.setEditable(false);
        text.setFont(new Font(Font.MONOSPACED, Font.PLAIN, text.getFont().getSize()));
        text.setCaretPosition(0);
        JOptionPane.showMessageDialog(this, new JScrollPane(text), "queries/" + r.file(),
                JOptionPane.PLAIN_MESSAGE);
    }

    private static String html(String s) {
        return "<html>" + Ui.escape(s) + "</html>";
    }
}
