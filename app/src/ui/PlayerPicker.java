package ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.FlowLayout;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import dao.PlayerDao;

// A small dialog for picking a free agent: type part of a name, search, then double-click a row
// (or select it and press OK).
public class PlayerPicker extends JDialog {

    public record Picked(String playerId, String name) {}

    private final JTextField name = new JTextField(20);
    private final JTable results = new JTable();
    private final JLabel status = new JLabel(" ");
    private final JButton ok = new JButton("OK");
    private Picked picked;

    // Opens the dialog and waits for it to close. Returns null if it was cancelled.
    public static Picked choose(Component parent, String startName) {
        PlayerPicker dialog = new PlayerPicker(parent, startName);
        dialog.setVisible(true);
        return dialog.picked;
    }

    private PlayerPicker(Component parent, String startName) {
        super(parent == null ? null : SwingUtilities.getWindowAncestor(parent),
              "Pick a free agent", Dialog.ModalityType.APPLICATION_MODAL);

        name.setText(startName == null ? "" : startName);
        JButton search = new JButton("Search");
        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        top.add(new JLabel("Name"));
        top.add(name);
        top.add(search);

        results.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);

        JButton cancel = new JButton("Cancel");
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(ok);
        buttons.add(cancel);
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);

        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        content.add(top, BorderLayout.NORTH);
        content.add(new JScrollPane(results), BorderLayout.CENTER);
        content.add(bottom, BorderLayout.SOUTH);
        setContentPane(content);

        search.addActionListener(e -> search());
        name.addActionListener(e -> search());
        ok.addActionListener(e -> pick());
        cancel.addActionListener(e -> dispose());
        results.getSelectionModel().addListSelectionListener(e -> ok.setEnabled(results.getSelectedRow() >= 0));
        results.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && results.rowAtPoint(e.getPoint()) >= 0) pick();
            }
        });
        // Enter on a row picks it instead of moving down a line
        bind(results, KeyEvent.VK_ENTER, "pick", this::pick, JComponent.WHEN_FOCUSED);
        Form.closeOnEscape(this);

        setSize(560, 420);
        setLocationRelativeTo(getOwner());
        ok.setEnabled(false);
        search();
    }

    private static void bind(JComponent on, int key, String id, Runnable action, int when) {
        on.getInputMap(when).put(KeyStroke.getKeyStroke(key, 0), id);
        on.getActionMap().put(id, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    private void search() {
        String n = name.getText().isBlank() ? null : name.getText().trim();
        status.setText("Searching...");
        Ui.background(this, () -> PlayerDao.searchFreeAgents(n), model -> {
            boolean more = model.trimTo(PlayerDao.SEARCH_LIMIT);
            ResultSetTableModel.install(results, model);
            // the id is needed to pick the player, but there's no reason to show it
            results.removeColumn(results.getColumnModel().getColumn(0));
            ok.setEnabled(false);
            if (model.getRowCount() == 0) status.setText("No free agents match that name.");
            else if (more) status.setText("Showing the first " + PlayerDao.SEARCH_LIMIT + " matches.");
            else status.setText(Ui.count(model.getRowCount(), "match", "matches"));
        });
    }

    private void pick() {
        int view = results.getSelectedRow();
        if (view < 0 || !(results.getModel() instanceof ResultSetTableModel m)) return;
        int row = results.convertRowIndexToModel(view);
        picked = new Picked((String) m.get(row, "player_id"), (String) m.get(row, "name"));
        dispose();
    }
}
