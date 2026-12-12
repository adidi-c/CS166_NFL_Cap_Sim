package ui;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import core.Money;
import core.Rejected;
import dao.ContractDao;
import dao.PlayerDao;
import dao.PlayerDao.PlayerForm;
import dao.TeamDao;

// Players tab: search on the left, the selected player's details and contract history on the
// right. Every field is checked here before anything goes to the database; the database's own
// constraints are still there as a backstop.
public class PlayersPanel extends JPanel {

    private enum Mode { VIEW, EDIT, NEW }

    // search
    private final JTextField searchName = new JTextField(14);
    private final JComboBox<String> searchPosition = new JComboBox<>();
    private final TeamCombo searchTeam;
    private final JTextField searchMinApy = new JTextField(8);
    private final JTable results = new JTable();
    private final JLabel resultCount = new JLabel(" ");

    // details
    private final JLabel idLabel = new JLabel("—");
    private final JTextField name = new JTextField(20);
    private final JComboBox<String> position = new JComboBox<>();
    private final JTextField birthDate = new JTextField(10);
    private final JTextField college = new JTextField(20);
    private final JTextField height = new JTextField(4);
    private final JTextField weight = new JTextField(4);
    private final Form details = Form.beside();
    private Form.Field nameField;
    private Form.Field birthField;
    private Form.Field collegeField;
    private Form.Field heightField;
    private Form.Field weightField;

    private final JButton newButton = new JButton("New");
    private final JButton editButton = new JButton("Edit");
    private final JButton saveButton = new JButton("Save");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton deleteButton = new JButton("Delete");

    private final JTable contracts = new JTable();
    private final JTable years = new JTable();

    private Mode mode = Mode.VIEW;
    private PlayerForm current;

    public PlayersPanel() {
        super(new BorderLayout());
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        List<String> positions = List.of();
        List<TeamDao.Team> teams = List.of();
        try {
            positions = PlayerDao.positions();
            teams = TeamDao.all();
        } catch (SQLException e) {
            Ui.error(null, e);
        }
        searchPosition.addItem("Any position");
        position.addItem("");
        for (String p : positions) {
            searchPosition.addItem(p);
            position.addItem(p);
        }
        searchTeam = new TeamCombo(teams, true);

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, searchSide(), detailSide());
        split.setResizeWeight(0.45);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        setMode(Mode.VIEW);
        search(null, null);
    }

    // ---- search side ----

    private JPanel searchSide() {
        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.insets = new Insets(2, 0, 2, 6);
        g.anchor = GridBagConstraints.WEST;
        g.gridy = 0;
        form.add(new JLabel("Name"), g);
        form.add(searchName, g);
        form.add(new JLabel("Position"), g);
        form.add(searchPosition, g);
        g.gridy = 1;
        form.add(new JLabel("Team"), g);
        form.add(searchTeam, g);
        form.add(new JLabel("Min APY"), g);
        form.add(searchMinApy, g);
        JButton go = new JButton("Search");
        g.gridy = 2;
        form.add(go, g);
        searchMinApy.setToolTipText("Average per year, e.g. 10M or 10,000,000");

        go.addActionListener(e -> search(null, null));
        searchName.addActionListener(e -> search(null, null));
        searchMinApy.addActionListener(e -> search(null, null));

        results.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        results.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showSelected();
        });

        JPanel side = new JPanel(new BorderLayout(0, 6));
        side.add(form, BorderLayout.NORTH);
        side.add(new JScrollPane(results), BorderLayout.CENTER);
        side.add(resultCount, BorderLayout.SOUTH);
        return side;
    }

    // Runs the search. After a save, selectId is the player to select and okMessage is the
    // "Added ..." text, shown once the results are in so the new search doesn't wipe it.
    private void search(String selectId, String okMessage) {
        String n = blankToNull(searchName.getText());
        String pos = searchPosition.getSelectedIndex() <= 0 ? null : (String) searchPosition.getSelectedItem();
        String team = searchTeam.selectedId();
        Long minApy;
        try {
            minApy = blankToNull(searchMinApy.getText()) == null ? null : Money.parse(searchMinApy.getText());
        } catch (IllegalArgumentException ex) {
            Ui.error(this, ex);
            return;
        }
        Ui.background(this, () -> PlayerDao.search(n, pos, team, minApy), model -> {
            boolean more = model.trimTo(PlayerDao.SEARCH_LIMIT);
            ResultSetTableModel.install(results, model);
            if (more) {
                resultCount.setText("Showing the first " + PlayerDao.SEARCH_LIMIT
                                    + " matches. Narrow the search to see more.");
            } else {
                resultCount.setText(Ui.count(model.getRowCount(), "match", "matches"));
            }
            if (selectId != null) selectInResults(selectId);
            if (okMessage != null) Ui.ok(okMessage);
        });
    }

    private void selectInResults(String playerId) {
        ResultSetTableModel m = (ResultSetTableModel) results.getModel();
        for (int r = 0; r < m.getRowCount(); r++) {
            if (playerId.equals(m.get(r, "player_id"))) {
                int view = results.convertRowIndexToView(r);
                results.setRowSelectionInterval(view, view);
                results.scrollRectToVisible(results.getCellRect(view, 0, true));
                return;
            }
        }
    }

    private String selectedId() {
        int view = results.getSelectedRow();
        if (view < 0 || !(results.getModel() instanceof ResultSetTableModel m)) return null;
        return (String) m.get(results.convertRowIndexToModel(view), "player_id");
    }

    private void showSelected() {
        String id = selectedId();
        if (mode != Mode.VIEW) setMode(Mode.VIEW);
        if (id == null) {
            clearDetails();
            setMode(Mode.VIEW);
            return;
        }
        record Details(PlayerForm player, ResultSetTableModel contracts) {}
        Ui.background(this, () -> new Details(PlayerDao.get(id), PlayerDao.contracts(id)), d -> {
            current = d.player();
            fill(current);
            ResultSetTableModel.install(contracts, d.contracts());
            ResultSetTableModel.install(years, ResultSetTableModel.empty());
            if (d.contracts().getRowCount() > 0) contracts.setRowSelectionInterval(0, 0);
            setMode(Mode.VIEW);
        });
    }

    // ---- detail side ----

    private JPanel detailSide() {
        details.row("Player id", idLabel);
        nameField = details.text("Full name", name).required().length(2, 80).hint("required");
        details.row("Position", position);
        birthField = details.text("Birth date", birthDate).rule(PlayersPanel::checkBirthDate)
                .hint("yyyy-mm-dd");
        collegeField = details.text("College", college).length(0, 80);
        heightField = details.text("Height (in)", height).intRange(60, 90).hint("60–90");
        weightField = details.text("Weight (lb)", weight).intRange(140, 420).hint("140–420");
        details.bindSubmit(saveButton, () -> mode != Mode.VIEW);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        for (JButton b : List.of(newButton, editButton, saveButton, cancelButton, deleteButton)) buttons.add(b);
        newButton.addActionListener(e -> {
            results.clearSelection();
            clearDetails();
            setMode(Mode.NEW);
            name.requestFocusInWindow();
        });
        editButton.addActionListener(e -> setMode(Mode.EDIT));
        cancelButton.addActionListener(e -> {
            fill(current);
            setMode(Mode.VIEW);
        });
        saveButton.addActionListener(e -> save());
        deleteButton.addActionListener(e -> delete());

        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.add(details.panel(), BorderLayout.CENTER);
        top.add(buttons, BorderLayout.SOUTH);

        contracts.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        contracts.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) showYears();
        });
        JPanel history = new JPanel(new GridBagLayout());
        GridBagConstraints h = new GridBagConstraints();
        h.gridx = 0;
        h.fill = GridBagConstraints.BOTH;
        h.weightx = 1;
        h.anchor = GridBagConstraints.WEST;
        h.insets = new Insets(6, 0, 2, 0);
        history.add(new JLabel("Contracts"), h);
        h.weighty = 1;
        history.add(new JScrollPane(contracts), h);
        h.weighty = 0;
        history.add(new JLabel("Contract years (selected contract)"), h);
        h.weighty = 1;
        history.add(new JScrollPane(years), h);

        JPanel side = new JPanel(new BorderLayout(0, 6));
        side.setBorder(BorderFactory.createEmptyBorder(0, 10, 0, 0));
        side.add(top, BorderLayout.NORTH);
        side.add(history, BorderLayout.CENTER);
        return side;
    }

    private static void checkBirthDate(String text) throws Rejected {
        if (text.isEmpty()) return;
        LocalDate born;
        try {
            born = LocalDate.parse(text);
        } catch (DateTimeParseException e) {
            throw new Rejected("Use yyyy-mm-dd");
        }
        if (born.isBefore(LocalDate.of(1920, 1, 1))) throw new Rejected("Has to be 1920 or later");
        if (born.isAfter(LocalDate.now())) throw new Rejected("Can't be in the future");
    }

    private void showYears() {
        int view = contracts.getSelectedRow();
        if (view < 0 || !(contracts.getModel() instanceof ResultSetTableModel m) || m.getRowCount() == 0) {
            ResultSetTableModel.install(years, ResultSetTableModel.empty());
            return;
        }
        int id = (Integer) m.get(contracts.convertRowIndexToModel(view), "contract_id");
        Ui.background(this, () -> ContractDao.years(id), model -> ResultSetTableModel.install(years, model));
    }

    private void fill(PlayerForm p) {
        idLabel.setText(p == null ? "—" : p.playerId() + "  (source: " + p.idSource() + ")");
        name.setText(p == null ? "" : p.fullName());
        position.setSelectedItem(p == null || p.position() == null ? "" : p.position());
        birthDate.setText(p == null || p.birthDate() == null ? "" : p.birthDate().toString());
        college.setText(p == null || p.college() == null ? "" : p.college());
        height.setText(p == null || p.heightIn() == null ? "" : p.heightIn().toString());
        weight.setText(p == null || p.weightLb() == null ? "" : p.weightLb().toString());
    }

    // nothing selected: an empty form and empty contract tables
    private void clearDetails() {
        current = null;
        fill(null);
        ResultSetTableModel.install(contracts, ResultSetTableModel.empty());
        ResultSetTableModel.install(years, ResultSetTableModel.empty());
    }

    private void setMode(Mode m) {
        mode = m;
        boolean editing = m != Mode.VIEW;
        for (JComponent f : List.of(name, position, birthDate, college, height, weight)) f.setEnabled(editing);
        newButton.setEnabled(!editing);
        editButton.setEnabled(!editing && current != null);
        deleteButton.setEnabled(!editing && current != null);
        cancelButton.setEnabled(editing);
        results.setEnabled(!editing);
        if (m == Mode.NEW) idLabel.setText("(new player, gets an APP- id)");
        // problems only show while editing; this also turns Save on or off
        details.setActive(editing);
    }

    // ---- save / delete ----

    private void save() {
        if (!details.check()) return;
        boolean isNew = mode == Mode.NEW;
        String pos = (String) position.getSelectedItem();
        LocalDate born = birthField.value() == null ? null : LocalDate.parse(birthField.value());
        PlayerForm f = new PlayerForm(isNew ? null : current.playerId(), nameField.value(),
                pos == null || pos.isEmpty() ? null : pos, born, collegeField.value(),
                heightField.integer(), weightField.integer(), isNew ? "app" : current.idSource());
        Ui.background(this, () -> {
            if (isNew) return PlayerDao.insert(f);
            PlayerDao.update(f);
            return f.playerId();
        }, id -> {
            setMode(Mode.VIEW);
            // search for the player by name so he shows up selected in the results
            searchName.setText(f.fullName());
            searchPosition.setSelectedIndex(0);
            searchTeam.setSelectedIndex(0);
            searchMinApy.setText("");
            search(id, (isNew ? "Added " : "Saved ") + f.fullName() + " (" + id + ")");
        });
    }

    private void delete() {
        if (current == null) return;
        PlayerForm p = current;
        if (!Ui.confirm(this, "Delete " + p.fullName() + "? This can't be undone.")) return;
        Ui.background(this, () -> {
            PlayerDao.delete(p.playerId(), p.fullName());
            return p;
        }, gone -> {
            current = null;
            search(null, "Deleted " + gone.fullName());
        });
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
