package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.sql.SQLException;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import core.Money;
import core.Rejected;
import core.Session;
import dao.ScenarioDao;
import dao.ScenarioDao.Eligible;
import dao.ScenarioDao.Move;
import dao.ScenarioDao.MoveType;
import dao.ScenarioDao.Scenario;
import dao.TeamDao;
import service.CapMoves;
import service.Simulator;
import service.Simulator.SimResult;
import service.Simulator.SimRow;

// Scenarios tab: what-if plans for one team and season. The list is on the left, and the selected
// scenario and its moves are on the right. Fans and analysts only see their own, admins see
// everyone's. Under the moves, a scenario can be simulated: its moves are made and measured inside a
// transaction that is rolled back. Only an admin can apply them for real.
public class ScenarioPanel extends JPanel {

    private List<TeamDao.Team> teams = List.of();

    private final ScenarioTable scenarios = new ScenarioTable();
    private final JTable list = new JTable(scenarios);
    private final JLabel count = new JLabel(" ");
    private final JButton newButton = new JButton("New");
    private final JButton renameButton = new JButton("Rename");
    private final JButton deleteButton = new JButton("Delete");

    private final JLabel title = new JLabel();
    private final JLabel about = new JLabel();
    private final JTextArea description = Form.wrappedText(2, 30);

    private final MoveTable moves = new MoveTable();
    private final JTable moveList = new JTable(moves);
    private final JLabel movesTitle = new JLabel("Moves");
    private final JLabel movesNote = new JLabel(" ");
    private final JButton addButton = new JButton("Add move");
    private final JButton removeButton = new JButton("Remove move");

    private final SimTable simRows = new SimTable();
    private final JTable simTable = new JTable(simRows);
    private final JButton runButton = new JButton("Run simulation");
    private final JButton applyButton = new JButton("Apply for real");
    private final JTextArea simNote = Form.wrappedText(2, 40);
    private final JTextArea simSource = Form.wrappedText(2, 40);

    // What the table shows is for this scenario with exactly these moves, and goes away as soon as
    // either changes. simAsked lets a run that finishes after that know its answer is out of date.
    private Integer simScenario;
    private Set<MoveKey> simMoves;
    private int simAsked;
    private boolean running;

    // answers can come back out of order, so only the newest request for each is shown
    private int listAsked;
    private int movesAsked;
    private boolean reloading;

    public ScenarioPanel() {
        super(new BorderLayout());
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        try {
            teams = TeamDao.all();
        } catch (SQLException e) {
            Ui.error(null, e);
        }

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, listSide(), detailSide());
        split.setResizeWeight(0.48);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        // pick up anything that changed while another tab was showing
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                reload(selectedId());
            }
        });

        showSelected();
        reload(null);
    }

    // ---- the list ----

    private JPanel listSide() {
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(newButton);
        buttons.add(Box.createHorizontalStrut(6));
        buttons.add(renameButton);
        buttons.add(Box.createHorizontalStrut(6));
        buttons.add(deleteButton);
        newButton.addActionListener(e -> create());
        renameButton.addActionListener(e -> rename());
        deleteButton.addActionListener(e -> delete());

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setAutoCreateRowSorter(true);
        list.setFillsViewportHeight(true);
        list.getTableHeader().setReorderingAllowed(false);
        int[] widths = {265, 42, 52, 115, 48, 88};
        for (int i = 0; i < widths.length; i++) {
            list.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        list.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !reloading) showSelected();
        });

        JPanel side = new JPanel(new BorderLayout(0, 6));
        side.setPreferredSize(new Dimension(615, 0));
        side.add(buttons, BorderLayout.NORTH);
        side.add(new JScrollPane(list), BorderLayout.CENTER);
        side.add(count, BorderLayout.SOUTH);
        return side;
    }

    // Reads the list again and selects selectId, if it's still there.
    private void reload(Integer selectId) {
        int asked = ++listAsked;
        Ui.background(this, () -> ScenarioDao.list(Session.isAdmin(), Session.userId()), rows -> {
            if (asked != listAsked) return;
            reloading = true;
            scenarios.set(rows);
            if (selectId != null) select(selectId);
            reloading = false;
            count.setText(Ui.count(rows.size(), "scenario", "scenarios")
                          + (Session.isAdmin() ? " from all users" : " of yours"));
            showSelected();
        });
    }

    private void select(int scenarioId) {
        for (int r = 0; r < scenarios.getRowCount(); r++) {
            if (scenarios.rows.get(r).id() == scenarioId) {
                int view = list.convertRowIndexToView(r);
                list.setRowSelectionInterval(view, view);
                list.scrollRectToVisible(list.getCellRect(view, 0, true));
                return;
            }
        }
    }

    private Scenario selected() {
        int view = list.getSelectedRow();
        return view < 0 ? null : scenarios.rows.get(list.convertRowIndexToModel(view));
    }

    private Integer selectedId() {
        Scenario s = selected();
        return s == null ? null : s.id();
    }

    // the owner or an admin; the DAO checks the same thing in its SQL
    private static boolean mine(Scenario s) {
        return s != null && (Session.isAdmin() || s.ownerId() == Session.userId());
    }

    // ---- the selected scenario ----

    private JPanel detailSide() {
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 3f));
        // a name someone typed is shown as it is, even if it looks like HTML
        title.putClientProperty("html.disable", true);
        about.setForeground(Color.GRAY);

        JPanel heading = new JPanel(new BorderLayout(0, 4));
        heading.add(title, BorderLayout.NORTH);
        heading.add(about, BorderLayout.CENTER);
        heading.add(description, BorderLayout.SOUTH);

        // the moves get the top half and the simulator the bottom half
        JPanel body = new JPanel(new GridLayout(2, 1, 0, 10));
        body.add(movesSection());
        body.add(simulationSection());

        JPanel side = new JPanel(new BorderLayout(0, 10));
        side.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 0));
        side.add(heading, BorderLayout.NORTH);
        side.add(body, BorderLayout.CENTER);
        return side;
    }

    private JPanel movesSection() {
        moveList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        moveList.setFillsViewportHeight(true);
        moveList.getTableHeader().setReorderingAllowed(false);
        int[] widths = {125, 35, 125, 90, 100, 100};
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        for (int i = 0; i < widths.length; i++) {
            moveList.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
            if (i >= MoveTable.FIRST_MONEY) moveList.getColumnModel().getColumn(i).setCellRenderer(right);
        }
        moveList.getSelectionModel().addListSelectionListener(e -> updateMoveButtons());
        addButton.addActionListener(e -> addMove());
        removeButton.addActionListener(e -> removeMove());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(addButton);
        buttons.add(Box.createHorizontalStrut(6));
        buttons.add(removeButton);
        buttons.add(Box.createHorizontalStrut(12));
        movesNote.setForeground(Color.GRAY);
        buttons.add(movesNote);

        JPanel section = new JPanel(new BorderLayout(0, 6));
        section.add(movesTitle, BorderLayout.NORTH);
        section.add(new JScrollPane(moveList), BorderLayout.CENTER);
        section.add(buttons, BorderLayout.SOUTH);
        return section;
    }

    private void updateMoveButtons() {
        boolean can = mine(selected());
        addButton.setEnabled(can);
        removeButton.setEnabled(can && moveList.getSelectedRow() >= 0);
    }

    private void showSelected() {
        Scenario s = selected();
        renameButton.setEnabled(mine(s));
        deleteButton.setEnabled(mine(s));
        int asked = ++movesAsked;
        if (s == null || !Integer.valueOf(s.id()).equals(simScenario)) clearSimulation();
        moves.set(List.of());
        movesTitle.setText(s == null ? "Moves" : "Moves (cap hit and base salary are for " + s.season() + ")");
        updateMoveButtons();
        updateSimButtons();
        if (s == null) {
            title.setText("No scenario selected");
            about.setText("Pick one on the left, or press New.");
            description.setText("");
            movesNote.setText(" ");
            return;
        }
        title.setText(s.name());
        about.setText(s.team() + " · " + s.season() + " · by " + s.owner());
        description.setText(s.description() == null ? "" : s.description());
        movesNote.setText("Loading...");
        Ui.background(this, () -> ScenarioDao.moves(s.id(), s.season()), rows -> {
            if (asked != movesAsked) return;
            moves.set(rows);
            movesNote.setText(rows.isEmpty() ? "No moves yet." : count(rows.size()));
            if (simScenario != null && !keysOf(rows).equals(simMoves)) clearSimulation();
            if (simScenario == null) {
                simNote.setText(rows.isEmpty() ? "No moves yet. Add one first, then run the simulation."
                        : "Run the simulation to see what " + (rows.size() == 1 ? "this move" : "these moves")
                          + " would do to " + s.team() + "'s cap.");
            }
            updateSimButtons();
        });
    }

    // ---- the simulation ----

    private JPanel simulationSection() {
        runButton.addActionListener(e -> simulate(false));
        applyButton.addActionListener(e -> simulate(true));
        // fans and analysts can look at what a scenario would do, but only admins can make it real
        applyButton.setVisible(Session.isAdmin());

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        buttons.add(runButton);
        buttons.add(Box.createHorizontalStrut(6));
        buttons.add(applyButton);

        JPanel top = new JPanel(new BorderLayout(0, 6));
        top.add(new JLabel("Simulation"), BorderLayout.NORTH);
        top.add(buttons, BorderLayout.CENTER);

        simTable.setFillsViewportHeight(true);
        simTable.setRowSelectionAllowed(false);
        simTable.getTableHeader().setReorderingAllowed(false);
        simTable.setDefaultRenderer(Object.class, new SimRenderer());
        int[] widths = {55, 120, 120, 115, 135};
        for (int i = 0; i < widths.length; i++) {
            simTable.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }

        simSource.setForeground(Color.GRAY);
        JPanel notes = new JPanel(new BorderLayout(0, 2));
        notes.add(simNote, BorderLayout.NORTH);
        notes.add(simSource, BorderLayout.CENTER);

        JPanel section = new JPanel(new BorderLayout(0, 6));
        section.add(top, BorderLayout.NORTH);
        section.add(new JScrollPane(simTable), BorderLayout.CENTER);
        section.add(notes, BorderLayout.SOUTH);
        return section;
    }

    // a move without the cap numbers, which change when the move is made; what makes two lists of
    // moves "the same" for deciding whether a result is still good
    private record MoveKey(int contractId, MoveType type, Long amount) {}

    private static Set<MoveKey> keysOf(List<Move> list) {
        return list.stream().map(m -> new MoveKey(m.contractId(), m.type(), m.amount()))
                .collect(Collectors.toSet());
    }

    private void updateSimButtons() {
        boolean ready = selected() != null && !moves.rows.isEmpty() && !running;
        runButton.setEnabled(ready);
        applyButton.setEnabled(ready);
    }

    // forgets the result, and makes any run still going ignore its answer
    private void clearSimulation() {
        simAsked++;
        simScenario = null;
        simMoves = null;
        simRows.set(List.of());
        simNote.setText(" ");
        simSource.setText(" ");
    }

    // Runs the moves in the background: a trial that's rolled back, or for admins the real thing.
    private void simulate(boolean applyForReal) {
        Scenario s = selected();
        if (s == null || running || moves.rows.isEmpty()) return;
        if (applyForReal) {
            int n = moves.rows.size();
            String what = n == 1 ? "its 1 move" : "all " + n + " moves";
            if (!Ui.confirm(this, "This makes " + what + " for real and can't be undone from the app.")) {
                return;
            }
        }
        clearSimulation();
        simScenario = s.id();
        simMoves = keysOf(moves.rows);
        int asked = simAsked;
        running = true;
        updateSimButtons();
        simNote.setText(applyForReal ? "Applying..." : "Running...");

        Ui.background(this, () -> Simulator.run(s.id(), applyForReal), result -> {
            running = false;
            // the answer is only shown if the scenario and its moves are still the ones that ran
            if (asked == simAsked) showResult(result);
            updateSimButtons();
            if (result.committed()) {
                Ui.ok("Applied " + count(result.moves()) + " to " + s.team() + " " + s.season() + ".");
                reload(s.id());
            }
        }, () -> {
            running = false;
            if (asked == simAsked) {
                simNote.setText("Nothing was saved.");
            }
            updateSimButtons();
        });
    }

    private void showResult(SimResult result) {
        simRows.set(result.rows());
        simNote.setText(result.committed()
                ? "Applied. " + (result.moves() == 1 ? "The move is" : "All " + result.moves() + " moves are")
                  + " saved."
                : "Nothing was saved. The moves ran inside a transaction that was rolled back.");
        List<String> ours = result.rows().stream().filter(r -> !r.overTheCap())
                .map(r -> String.valueOf(r.season())).toList();
        simSource.setText(ours.isEmpty() ? " "
                : "Cap space now is OverTheCap's number where they have one. " + String.join(", ", ours)
                  + (ours.size() == 1 ? " has no report, so it's ours." : " have no report, so they're ours."));
    }

    // ---- moves ----

    private void addMove() {
        Scenario s = selected();
        if (!mine(s)) return;
        NewMove m = AddMoveDialog.choose(this, s);
        if (m == null) return;
        Ui.background(this, () -> {
            ScenarioDao.addMove(s.id(), m.who().contractId(), m.type(), m.amount());
            return m;
        }, done -> {
            reload(s.id());
            Ui.ok("Added " + m.who().player() + " (" + describe(m.type(), m.amount()) + ") to '"
                  + s.name() + "'.");
        });
    }

    private void removeMove() {
        Scenario s = selected();
        int row = moveList.getSelectedRow();
        if (!mine(s) || row < 0) return;
        Move m = moves.rows.get(row);
        removeButton.setEnabled(false);
        Ui.background(this, () -> {
            ScenarioDao.removeMove(s.id(), m.contractId());
            return m;
        }, gone -> {
            reload(s.id());
            Ui.ok("Removed " + gone.player() + " from '" + s.name() + "'.");
        });
    }

    // "cut before June 1" or "restructure $300,000"
    private static String describe(MoveType type, Long amount) {
        return type == MoveType.RESTRUCTURE ? "restructure " + Money.format(amount)
                : type.toString().replace("Cut", "cut");
    }

    // ---- create, rename, delete ----

    private void create() {
        Details d = DetailsDialog.forNew(this, teams);
        if (d == null) return;
        Ui.background(this, () -> ScenarioDao.create(d.team(), d.season(), d.name(), d.description()), id -> {
            reload(id);
            Ui.ok("Created '" + d.name() + "' for " + d.team() + " " + d.season() + ".");
        });
    }

    private void rename() {
        Scenario s = selected();
        if (!mine(s)) return;
        Details d = DetailsDialog.forRename(this, s);
        if (d == null) return;
        Ui.background(this, () -> {
            ScenarioDao.rename(s.id(), d.name(), d.description());
            return s.id();
        }, id -> {
            reload(id);
            Ui.ok(d.name().equals(s.name()) ? "Saved '" + d.name() + "'."
                    : "Renamed '" + s.name() + "' to '" + d.name() + "'.");
        });
    }

    private void delete() {
        Scenario s = selected();
        if (!mine(s)) return;
        // counted fresh, so the question is right even if the list is out of date
        Ui.background(this, () -> ScenarioDao.moveCount(s.id()), n -> {
            String what = n == 0 ? "'" + s.name() + "'? It has no moves."
                    : "'" + s.name() + "' and its " + count(n) + "?";
            if (!Ui.confirm(this, "Delete " + what)) return;
            Ui.background(this, () -> {
                ScenarioDao.delete(s.id());
                return s.id();
            }, id -> {
                reload(null);
                Ui.ok("Deleted '" + s.name() + "'" + (n == 0 ? "." : " and its " + count(n) + "."));
            });
        });
    }

    private static String count(int n) {
        return Ui.count(n, "move", "moves");
    }

    // ---- the dialogs ----

    // what the New and Rename dialogs hand back; team and season are only used for a new one
    private record Details(String name, String description, String team, int season) {}

    // Name and description, plus team and season for a new scenario. It stays open until the name
    // will do or it's cancelled.
    private static final class DetailsDialog extends JDialog {

        private final JTextField name = new JTextField(28);
        private final JTextField description = new JTextField(28);
        private final Form form = new Form();
        private final TeamCombo team;
        private final JComboBox<Integer> season;
        private Details result;

        // both return null if the dialog was cancelled
        static Details forNew(Component parent, List<TeamDao.Team> teams) {
            TeamCombo team = new TeamCombo(teams, false);
            team.select(TeamCombo.DEFAULT_TEAM);
            DetailsDialog d = new DetailsDialog(parent, "New scenario", "Create", team,
                    new JComboBox<>(ScenarioDao.SEASONS.toArray(new Integer[0])));
            d.setVisible(true);
            return d.result;
        }

        static Details forRename(Component parent, Scenario s) {
            DetailsDialog d = new DetailsDialog(parent, "Rename scenario", "Save", null, null);
            d.name.setText(s.name());
            d.name.selectAll();
            d.description.setText(s.description() == null ? "" : s.description());
            d.setVisible(true);
            return d.result;
        }

        private DetailsDialog(Component parent, String heading, String action, TeamCombo team,
                              JComboBox<Integer> season) {
            super(SwingUtilities.getWindowAncestor(parent), heading, Dialog.ModalityType.APPLICATION_MODAL);
            this.team = team;
            this.season = season;

            form.text("Name", name).rule(ScenarioDao::checkName);
            if (team != null) {
                form.row("Team", team);
                form.row("Season", season);
            }
            description.setToolTipText("Optional");
            form.row("Description", description);

            JButton ok = new JButton(action);
            ok.addActionListener(e -> accept());
            form.bindSubmit(ok, () -> true);
            Form.dialogButtons(this, form.panel(), ok);
        }

        private void accept() {
            if (!form.check()) {
                name.requestFocusInWindow();
                return;
            }
            // the same trim checkName does
            result = new Details(name.getText().trim(), description.getText(),
                    team == null ? null : team.selectedId(),
                    season == null ? 0 : (Integer) season.getSelectedItem());
            dispose();
        }
    }

    // what the "Add move" dialog hands back; amount is null for a cut
    private record NewMove(Eligible who, MoveType type, Long amount) {}

    // "Add move": one of the contracts the scenario can still use, what to do with it, and how much
    // for a restructure. A refused amount is explained under the box and the dialog stays open.
    private static final class AddMoveDialog extends JDialog {

        private final JComboBox<Eligible> player = new JComboBox<>();
        private final JLabel money = new JLabel(" ");
        private final JComboBox<MoveType> type = new JComboBox<>(MoveType.values());
        private final JTextField amount = new JTextField(14);
        private final JLabel most = new JLabel(" ");
        private final JButton ok = new JButton("Add");
        private final Form form = new Form().wrapMessagesAt(30);
        private final Form.Field amountField;
        private final int season;
        private NewMove result;

        // opens the dialog and waits for it to close; returns null if it was cancelled
        static NewMove choose(Component parent, Scenario s) {
            AddMoveDialog d = new AddMoveDialog(parent, s);
            d.setVisible(true);
            return d.result;
        }

        private AddMoveDialog(Component parent, Scenario s) {
            super(SwingUtilities.getWindowAncestor(parent), "Add a move: " + s.team() + " " + s.season(),
                  Dialog.ModalityType.APPLICATION_MODAL);
            season = s.season();
            player.setPrototypeDisplayValue(
                    new Eligible(0, "A reasonably long player name", "WR", 99_999_999L, 0));
            player.setMaximumRowCount(20);
            money.setForeground(Color.GRAY);
            most.setForeground(Color.GRAY);
            // wide enough for the biggest hint, so the dialog doesn't need resizing as it changes
            Form.sizedFor(most, "max $888,888,888");
            amount.setToolTipText("e.g. 5,000,000 or 5M");

            JPanel amountRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            amountRow.add(amount);
            amountRow.add(Box.createHorizontalStrut(10));
            amountRow.add(most);

            form.row("Player", player);
            form.row("", money);
            form.row("Move", type);
            // only enabled for a restructure, and a disabled field is never checked
            amountField = form.text("Amount", amount, amountRow).required().money().rule(this::checkAmount);
            form.bindSubmit(ok, () -> player.getSelectedItem() != null);

            player.addActionListener(e -> refresh());
            type.addActionListener(e -> refresh());
            ok.addActionListener(e -> accept());
            Form.dialogButtons(this, form.panel(), ok);
            refresh();

            money.setText("Loading players...");
            Ui.background(this, () -> ScenarioDao.eligible(s.id()), list -> {
                list.forEach(player::addItem);
                refresh();
                if (list.isEmpty()) {
                    money.setText("No contracts left to add for " + s.team() + " in " + season + ".");
                }
            });
        }

        // redoes everything that depends on the chosen player and kind of move
        private void refresh() {
            Eligible who = (Eligible) player.getSelectedItem();
            boolean restructure = type.getSelectedItem() == MoveType.RESTRUCTURE;
            amount.setEnabled(restructure);
            money.setText(who == null ? " " : season + " base salary " + Money.format(who.baseSalary()));
            most.setText(restructure && who != null
                    ? "max " + Money.format(CapMoves.mostConvertible(who.baseSalary())) : " ");
            form.check();
        }

        // the same limit a real restructure has, for the chosen player's base salary
        private void checkAmount(String text) throws Rejected {
            Eligible who = (Eligible) player.getSelectedItem();
            if (who != null) CapMoves.checkRestructureAmount(who.baseSalary(), season, Money.parse(text));
        }

        private void accept() {
            Eligible who = (Eligible) player.getSelectedItem();
            if (who == null) return;
            if (!form.check()) {
                amount.requestFocusInWindow();
                return;
            }
            MoveType kind = (MoveType) type.getSelectedItem();
            result = new NewMove(who, kind, kind == MoveType.RESTRUCTURE ? amountField.amount() : null);
            dispose();
        }
    }

    // the list on the left; sorting is left to the table
    private static final class ScenarioTable extends AbstractTableModel {

        private static final String[] COLUMNS = {"Name", "Team", "Season", "Owner", "Moves", "Created"};
        private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd");

        private List<Scenario> rows = List.of();

        void set(List<Scenario> scenarios) {
            rows = scenarios;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return column == 2 || column == 4 ? Integer.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Scenario s = rows.get(row);
            return switch (column) {
                case 0 -> s.name();
                case 1 -> s.team();
                case 2 -> s.season();
                case 3 -> s.owner();
                case 4 -> s.moves();
                // year first, so sorting the text sorts by time
                default -> s.created().toLocalDateTime().format(WHEN);
            };
        }
    }

    // the moves, in the order the query gives them: biggest cap hit first
    private static final class MoveTable extends AbstractTableModel {

        static final int FIRST_MONEY = 3;

        private List<Move> rows = List.of();

        void set(List<Move> list) {
            rows = list;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return 6;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "Player";
                case 1 -> "Pos";
                case 2 -> "Move";
                case 3 -> "Amount";
                case 4 -> "Cap hit";
                default -> "Base salary";
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            Move m = rows.get(row);
            return switch (column) {
                case 0 -> m.player();
                case 1 -> m.position() == null ? "—" : m.position();
                case 2 -> m.type();
                case 3 -> Money.format(m.amount());
                case 4 -> Money.format(m.capNumber());
                default -> Money.format(m.baseSalary());
            };
        }
    }

    // the simulation results, one row per season
    private static final class SimTable extends AbstractTableModel {

        private static final String[] COLUMNS =
                {"Season", "Cap space now", "After moves", "Change", "Dead money added"};

        private List<SimRow> rows = List.of();

        void set(List<SimRow> list) {
            rows = list;
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Object getValueAt(int row, int column) {
            SimRow r = rows.get(row);
            return switch (column) {
                case 0 -> String.valueOf(r.season());
                case 1 -> Money.format(r.before());
                case 2 -> Money.format(r.after());
                case 3 -> (r.change() > 0 ? "+" : "") + Money.format(r.change());
                default -> Money.format(r.deadAdded());
            };
        }
    }

    // numbers on the right, and a change that's green when the team gains cap space, red when it loses
    private static final class SimRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                       boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value, selected, focus, row, column);
            setHorizontalAlignment(column == 0 ? SwingConstants.LEFT : SwingConstants.RIGHT);
            setForeground(table.getForeground());
            if (column == 3) {
                long change = ((SimTable) table.getModel()).rows.get(row).change();
                if (change > 0) setForeground(Ui.OK_GREEN);
                if (change < 0) setForeground(Ui.ERROR_RED);
            }
            return this;
        }
    }
}
