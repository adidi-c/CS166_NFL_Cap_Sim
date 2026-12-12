package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.sql.SQLException;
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
import javax.swing.table.AbstractTableModel;
import core.Session;
import dao.TeamDao;
import dao.UserDao;
import dao.UserDao.User;
import dao.UserDao.UserForm;

// Users tab. Admins get every user on the left and can add, edit and delete them on the right.
// Everyone else only sees their own profile, read-only.
public class UsersPanel extends JPanel {

    private enum Mode { VIEW, EDIT, NEW }

    private final boolean admin = Session.isAdmin();

    private final UserTable users = new UserTable();
    private final JTable list = new JTable(users);
    private final JLabel count = new JLabel(" ");

    private final JTextField username = new JTextField(20);
    private final JTextField displayName = new JTextField(20);
    private final JTextField email = new JTextField(24);
    private final JComboBox<String> role = new JComboBox<>(UserDao.ROLES.toArray(new String[0]));
    private final TeamCombo team;
    private final JLabel scenarios = new JLabel("—");
    private final Form details = Form.beside();
    private Form.Field usernameField;
    private Form.Field nameField;
    private Form.Field emailField;

    private final JButton newButton = new JButton("New");
    private final JButton editButton = new JButton("Edit");
    private final JButton saveButton = new JButton("Save");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton deleteButton = new JButton("Delete");

    private Mode mode = Mode.VIEW;
    private User current;

    // answers can come back out of order, so only the newest list is shown
    private int listAsked;
    private boolean reloading;

    public UsersPanel() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        List<TeamDao.Team> teams = List.of();
        try {
            teams = TeamDao.all();
        } catch (SQLException e) {
            Ui.error(null, e);
        }
        team = new TeamCombo(teams, "None");

        if (!admin) {
            JLabel banner = new JLabel("Only admins can manage users. This is your own profile.");
            banner.setOpaque(true);
            banner.setBackground(new Color(0xFFF4D6));
            banner.setForeground(new Color(0x5C4400));
            banner.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
            add(banner, BorderLayout.NORTH);
            add(detailSide(), BorderLayout.WEST);
            setMode(Mode.VIEW);
            Ui.background(this, () -> UserDao.get(Session.userId()), this::fill);
            return;
        }

        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, listSide(), detailSide());
        split.setResizeWeight(0.6);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        // scenario counts change on the Scenarios tab, so read them again when coming back
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                if (mode == Mode.VIEW) reload(selectedId(), null);
            }
        });

        setMode(Mode.VIEW);
        reload(null, null);
    }

    // ---- the list (admins only) ----

    private JPanel listSide() {
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setAutoCreateRowSorter(true);
        list.setFillsViewportHeight(true);
        list.getTableHeader().setReorderingAllowed(false);
        int[] widths = {130, 150, 220, 60, 50, 80};
        for (int i = 0; i < widths.length; i++) {
            list.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        }
        list.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting() && !reloading) showSelected();
        });

        JPanel side = new JPanel(new BorderLayout(0, 6));
        side.setPreferredSize(new Dimension(700, 0));
        side.add(new JScrollPane(list), BorderLayout.CENTER);
        side.add(count, BorderLayout.SOUTH);
        return side;
    }

    // Reads the list again and selects selectId if it's still there. okMessage is shown once the
    // list is in, like the Players tab does after a save.
    private void reload(Integer selectId, String okMessage) {
        int asked = ++listAsked;
        Ui.background(this, UserDao::list, rows -> {
            if (asked != listAsked) return;
            reloading = true;
            users.set(rows);
            if (selectId != null) select(selectId);
            reloading = false;
            count.setText(Ui.count(rows.size(), "user", "users"));
            showSelected();
            if (okMessage != null) Ui.ok(okMessage);
        });
    }

    private void select(int userId) {
        for (int r = 0; r < users.getRowCount(); r++) {
            if (users.rows.get(r).userId() == userId) {
                int view = list.convertRowIndexToView(r);
                list.setRowSelectionInterval(view, view);
                list.scrollRectToVisible(list.getCellRect(view, 0, true));
                return;
            }
        }
    }

    private User selected() {
        int view = list.getSelectedRow();
        return view < 0 ? null : users.rows.get(list.convertRowIndexToModel(view));
    }

    private Integer selectedId() {
        User u = selected();
        return u == null ? null : u.userId();
    }

    private void showSelected() {
        fill(selected());
        setMode(Mode.VIEW);
    }

    // ---- the details ----

    private JPanel detailSide() {
        usernameField = details.text("Username", username).required().length(0, 40);
        nameField = details.text("Display name", displayName).required().length(0, 80);
        emailField = details.text("Email", email).required().length(0, 120);
        details.row("Role", role);
        details.row("Favorite team", team);
        details.row("Saved scenarios", scenarios);
        details.bindSubmit(saveButton, () -> mode != Mode.VIEW);

        JPanel top = new JPanel(new BorderLayout(0, 8));
        top.add(details.panel(), BorderLayout.CENTER);
        if (admin) {
            JPanel buttons = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
            for (JButton b : List.of(newButton, editButton, saveButton, cancelButton, deleteButton)) buttons.add(b);
            newButton.addActionListener(e -> {
                list.clearSelection();
                fill(null);
                setMode(Mode.NEW);
                username.requestFocusInWindow();
            });
            editButton.addActionListener(e -> setMode(Mode.EDIT));
            cancelButton.addActionListener(e -> {
                fill(current);
                setMode(Mode.VIEW);
            });
            saveButton.addActionListener(e -> save());
            deleteButton.addActionListener(e -> delete());
            top.add(buttons, BorderLayout.SOUTH);
        }

        JPanel side = new JPanel(new BorderLayout());
        side.setBorder(BorderFactory.createEmptyBorder(0, admin ? 12 : 0, 0, 0));
        side.add(top, BorderLayout.NORTH);
        return side;
    }

    private void fill(User u) {
        current = u;
        username.setText(u == null ? "" : u.username());
        displayName.setText(u == null ? "" : u.displayName());
        email.setText(u == null ? "" : u.email());
        role.setSelectedItem(u == null ? "fan" : u.role());
        if (u == null || u.favoriteTeam() == null) team.setSelectedIndex(0);
        else team.select(u.favoriteTeam());
        scenarios.setText(u == null ? "—" : String.valueOf(u.scenarios()));
    }

    private void setMode(Mode m) {
        mode = m;
        boolean editing = m != Mode.VIEW;
        for (JComponent f : List.of(username, displayName, email, role, team)) f.setEnabled(editing);
        newButton.setEnabled(!editing);
        editButton.setEnabled(!editing && current != null);
        deleteButton.setEnabled(!editing && current != null);
        cancelButton.setEnabled(editing);
        list.setEnabled(!editing);
        // problems only show while editing; this also turns Save on or off
        details.setActive(editing);
    }

    // ---- save / delete ----

    // If the database refuses it (a taken username, say), the form stays open with what was typed.
    private void save() {
        if (!details.check()) return;
        boolean isNew = mode == Mode.NEW;
        UserForm f = new UserForm(isNew ? null : current.userId(), usernameField.value(),
                nameField.value(), emailField.value(), (String) role.getSelectedItem(), team.selectedId());
        Ui.background(this, () -> {
            if (isNew) return UserDao.insert(f);
            UserDao.update(f);
            return f.userId();
        }, id -> {
            setMode(Mode.VIEW);
            reload(id, (isNew ? "Added " : "Saved ") + f.username() + ".");
        });
    }

    private void delete() {
        User u = current;
        if (u == null) return;
        // counted fresh, so the question is right even if the list is out of date
        Ui.background(this, () -> UserDao.checkDelete(u.userId()), n -> {
            String also = n == 0 ? "They have no saved scenarios."
                    : "This also deletes their " + Ui.count(n, "saved scenario", "saved scenarios") + ".";
            if (!Ui.confirm(this, "Delete " + u.username() + "? " + also)) return;
            Ui.background(this, () -> {
                UserDao.delete(u.userId(), u.username());
                return u;
            }, gone -> reload(null, "Deleted " + gone.username()
                    + (n == 0 ? "." : " and " + Ui.count(n, "saved scenario", "saved scenarios") + ".")));
        });
    }

    private static final class UserTable extends AbstractTableModel {

        private static final String[] COLUMNS = {"Username", "Name", "Email", "Role", "Team", "Scenarios"};

        private List<User> rows = List.of();

        void set(List<User> list) {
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
        public Class<?> getColumnClass(int column) {
            return column == 5 ? Integer.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            User u = rows.get(row);
            return switch (column) {
                case 0 -> u.username();
                case 1 -> u.displayName();
                case 2 -> u.email();
                case 3 -> u.role();
                case 4 -> u.favoriteTeam() == null ? "—" : u.favoriteTeam();
                default -> u.scenarios();
            };
        }
    }
}
