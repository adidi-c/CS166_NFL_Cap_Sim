package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import core.Money;
import core.Rejected;
import dao.ContractDao;
import dao.ContractDao.ActiveContract;
import dao.TeamDao;
import db.Database;
import db.Tx;
import service.CapMoves;
import service.CapMoves.PlayerAsset;
import service.CapMoves.Trade;
import service.CapMoves.TradeCost;

// The Trade sub-tab, laid out like a video game trade screen: one card per team, each with its
// roster on top and the players it's sending underneath. Every change to the deal re-runs
// CapMoves.previewTrade, so both cards show what the trade does to their cap space before
// anything is recorded.
final class TradePanel extends JPanel {

    private static final String RIGHT_TEAM = "LV";

    private final List<TeamDao.Team> teams;
    private final boolean admin;
    private final JTextField date = new JTextField(LocalDate.now().toString(), 10);
    private final JLabel dateError = new JLabel(" ");
    private final TeamCard left;
    private final TeamCard right;
    private final JLabel summary = new JLabel(" ");
    private final JButton clear = new JButton("Clear");
    private final JButton record = new JButton("Record trade");

    // the season the rosters were loaded for, which is the year of the last good date
    private int season;
    private int previewAsked;
    // whether the newest preview accepted the deal as it stands
    private boolean previewOk;

    TradePanel(List<TeamDao.Team> teams, boolean admin) {
        super(new BorderLayout(0, 10));
        this.teams = teams;
        this.admin = admin;
        setBorder(BorderFactory.createEmptyBorder(10, 4, 4, 4));
        LocalDate d = parseDate();
        season = d != null ? d.getYear() : CapMoves.MOVE_SEASONS.get(0);

        left = new TeamCard(TeamCombo.DEFAULT_TEAM);
        right = new TeamCard(RIGHT_TEAM);

        date.setToolTipText("yyyy-MM-dd");
        dateError.setForeground(Ui.ERROR_RED);
        JPanel dateRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        dateRow.add(new JLabel("Date"));
        dateRow.add(Box.createHorizontalStrut(10));
        dateRow.add(date);
        dateRow.add(Box.createHorizontalStrut(10));
        dateRow.add(dateError);

        JPanel cards = new JPanel(new GridBagLayout());
        GridBagConstraints g = new GridBagConstraints();
        g.gridy = 0;
        g.fill = GridBagConstraints.BOTH;
        g.weighty = 1;
        g.weightx = 1;
        cards.add(left, g);
        g.weightx = 0;
        g.fill = GridBagConstraints.NONE;
        cards.add(swapArrows(), g);
        g.weightx = 1;
        g.fill = GridBagConstraints.BOTH;
        cards.add(right, g);

        // the one button that matters, so it gets the accent color
        Color accent = UIManager.getColor("Component.accentColor");
        if (accent != null) {
            record.setBackground(accent);
            record.setForeground(Color.WHITE);
        }
        record.setFont(record.getFont().deriveFont(Font.BOLD));
        record.setEnabled(false);
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(clear);
        buttons.add(record);
        JPanel bottom = new JPanel(new BorderLayout(10, 0));
        bottom.add(summary, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);

        add(dateRow, BorderLayout.NORTH);
        add(cards, BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);

        Form.onTyping(date, this::dateChanged);
        clear.addActionListener(e -> {
            left.clearPackage();
            right.clearPackage();
            dealChanged();
        });
        record.addActionListener(e -> record());

        left.load();
        right.load();
        dealChanged();
    }

    // the arrows between the two cards
    private static JComponent swapArrows() {
        JPanel arrows = new JPanel();
        arrows.setLayout(new BoxLayout(arrows, BoxLayout.Y_AXIS));
        for (String arrow : List.of("→", "←")) {
            JLabel l = new JLabel(arrow);
            l.setFont(l.getFont().deriveFont(Font.BOLD, 26f));
            l.setForeground(Color.GRAY);
            l.setAlignmentX(CENTER_ALIGNMENT);
            arrows.add(l);
        }
        arrows.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
        return arrows;
    }

    // Called when the admin types in the date box. Moving into the other season reloads both
    // rosters, since who's on a team (and his cap hit) depends on the season.
    private void dateChanged() {
        LocalDate d = tradeDate();
        if (d != null && d.getYear() != season) {
            season = d.getYear();
            left.clearPackage();
            right.clearPackage();
            left.load();
            right.load();
        }
        dealChanged();
    }

    // the date box as a date, or null if it isn't one
    private LocalDate parseDate() {
        try {
            return LocalDate.parse(date.getText().trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    // The date box as a date in a season we can trade in, or null with the problem shown next
    // to it.
    private LocalDate tradeDate() {
        LocalDate d = parseDate();
        if (d == null) {
            dateError.setText("Use yyyy-MM-dd, like " + LocalDate.now() + ".");
            return null;
        }
        if (!CapMoves.MOVE_SEASONS.contains(d.getYear())) {
            dateError.setText("Trades have to be dated in " + CapMoves.moveSeasonsText() + ".");
            return null;
        }
        dateError.setText(" ");
        return d;
    }

    private TeamCard other(TeamCard card) {
        return card == left ? right : left;
    }

    // A card's dropdown changed. Picking the team the other card already has swaps the two.
    private void teamPicked(TeamCard card, TeamDao.Team picked) {
        TeamCard other = other(card);
        if (picked.id().equals(other.team.id())) other.switchTo(card.team);
        card.switchTo(picked);
        dealChanged();
    }

    // the deal as it stands: the left card's players first, then the right card's
    private Trade trade(LocalDate d) {
        List<PlayerAsset> players = new ArrayList<>();
        for (TeamCard card : List.of(left, right)) {
            for (ActiveContract a : card.sending.all) {
                players.add(new PlayerAsset(a.playerId(), card.team.id(), other(card).team.id()));
            }
        }
        return new Trade(d, players, List.of());
    }

    private record Preview(Long leftSpace, Long rightSpace, List<TradeCost> costs, String refusal) {}

    // Re-runs the preview for whatever the deal is now. Previews can come back out of order, so
    // each one gets a number and only the newest is shown.
    private void dealChanged() {
        int asked = ++previewAsked;
        previewOk = false;
        left.headings();
        right.headings();
        updateButtons();

        LocalDate d = tradeDate();
        if (d == null) {
            showSummary("Fix the date to see what the trade does.", true);
            return;
        }
        Trade trade = trade(d);
        String leftTeam = left.team.id();
        String rightTeam = right.team.id();
        int s = d.getYear();
        Ui.background(this, () -> {
            Long leftSpace = capSpace(leftTeam, s);
            Long rightSpace = capSpace(rightTeam, s);
            if (trade.players().isEmpty()) return new Preview(leftSpace, rightSpace, List.of(), null);
            try (Connection c = Database.get().open()) {
                return new Preview(leftSpace, rightSpace, CapMoves.previewTrade(c, trade), null);
            } catch (Rejected r) {
                return new Preview(leftSpace, rightSpace, List.of(), r.getMessage());
            }
        }, p -> {
            if (asked == previewAsked) show(p);
        });
    }

    // runs in the background
    private static Long capSpace(String team, int season) throws SQLException {
        ContractDao.CapSummary sum = ContractDao.capSummary(team, season);
        return sum == null ? null : sum.capSpace();
    }

    private void show(Preview p) {
        Map<String, Long> change = new HashMap<>();
        Map<String, Long> dead = new HashMap<>();
        for (TradeCost cost : p.costs()) {
            // the sender drops his cap hit but keeps the bonus; the receiver takes him on without it
            change.merge(cost.fromTeam(), cost.capNumber() - cost.deadMoney(), Long::sum);
            change.merge(cost.toTeam(), -cost.newCapNumber(), Long::sum);
            dead.put(cost.playerId(), cost.deadMoney());
        }
        boolean refused = p.refusal() != null;
        left.showCap(p.leftSpace(), refused ? null : change.getOrDefault(left.team.id(), 0L));
        right.showCap(p.rightSpace(), refused ? null : change.getOrDefault(right.team.id(), 0L));
        left.sending.setDeadMoney(dead);
        right.sending.setDeadMoney(dead);

        if (refused) {
            showSummary(p.refusal(), true);
        } else if (p.costs().isEmpty()) {
            showSummary("Add players from either roster to build the trade.", false);
        } else {
            showSummary(left.sendsText() + ", " + right.sendsText() + ".", false);
            previewOk = true;
        }
        updateButtons();
    }

    private void showSummary(String text, boolean problem) {
        summary.setForeground(problem ? Ui.ERROR_RED : Color.GRAY);
        summary.setText(text);
    }

    private void updateButtons() {
        boolean any = !left.sending.all.isEmpty() || !right.sending.all.isEmpty();
        clear.setEnabled(any);
        record.setEnabled(admin && any && previewOk);
    }

    private void record() {
        LocalDate d = tradeDate();
        if (!admin || d == null) return;
        Trade trade = trade(d);
        if (trade.players().isEmpty()) return;

        List<String> moves = new ArrayList<>();
        for (TeamCard card : List.of(left, right)) {
            for (ActiveContract a : card.sending.all) {
                moves.add(a.player() + " " + card.team.id() + " → " + other(card).team.id());
            }
        }
        if (!Ui.confirm(this, "Record this trade, dated " + d + "?\n\n" + String.join("\n", moves)
                              + "\n\nThis changes the real data.")) {
            return;
        }
        Ui.background(this, () -> {
            try (Connection c = Database.get().open()) {
                return Tx.run(c, conn -> CapMoves.trade(conn, trade));
            }
        }, tradeId -> {
            Ui.ok("Trade " + tradeId + " recorded: " + String.join(", ", moves) + ".");
            left.clearPackage();
            right.clearPackage();
            left.load();
            right.load();
            dealChanged();
        },
                // Nothing was saved and the deal stays as it was, so the one bad player can be
                // taken back. Somebody probably moved him in the meantime, so reload the rosters.
                this::reload);
    }

    // Reloads both rosters, for when the tab comes back into view after a move somewhere else.
    // The players already in the deal stay in it.
    void reload() {
        left.load();
        right.load();
        dealChanged();
    }

    // ---- one side of the trade ----

    private final class TeamCard extends JPanel {

        private final TeamCombo combo = new TeamCombo(teams, false);
        private final JPanel stripe = new JPanel();
        private final JLabel capTitle = small("");
        private final JLabel before = new JLabel(" ");
        private final JLabel after = new JLabel(" ");
        private final JLabel change = new JLabel(" ");
        private final JTextField filter = new JTextField(12);
        private final ContractTable roster = new ContractTable(false);
        private final ContractTable sending = new ContractTable(true);
        private final JTable rosterTable = new JTable(roster);
        private final JTable sendingTable = new JTable(sending);
        private final JLabel sendingTitle = small("");
        private final JLabel sendingTotal = small("");
        private final JButton add = new JButton("Add to trade ↓");
        private final JButton takeBack = new JButton("↑ Take back");

        private TeamDao.Team team;
        // set while the dropdown is changed from code, so it doesn't count as a pick
        private boolean quiet;
        private int loadAsked;

        TeamCard(String teamId) {
            super(new GridBagLayout());
            setBackground(UIManager.getColor("Table.background"));
            setBorder(BorderFactory.createLineBorder(UIManager.getColor("Component.borderColor")));

            quiet = true;
            combo.select(teamId);
            quiet = false;
            team = (TeamDao.Team) combo.getSelectedItem();
            combo.setFont(combo.getFont().deriveFont(Font.BOLD, combo.getFont().getSize2D() + 3f));

            after.setFont(after.getFont().deriveFont(Font.BOLD, after.getFont().getSize2D() + 4f));
            before.setForeground(Color.GRAY);
            JLabel arrow = new JLabel("→");
            arrow.setForeground(Color.GRAY);
            JPanel capRow = row(before, arrow, after, change);

            filter.putClientProperty("JTextField.placeholderText", "Filter by name or position");
            setUpTable(rosterTable, ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
            setUpTable(sendingTable, ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);

            GridBagConstraints g = new GridBagConstraints();
            g.gridx = 0;
            g.gridy = 0;
            g.weightx = 1;
            g.fill = GridBagConstraints.HORIZONTAL;
            stripe.setPreferredSize(new Dimension(0, 5));
            add(stripe, g);

            g.insets = new Insets(10, 12, 0, 12);
            g.gridy++;
            add(combo, g);
            g.insets = new Insets(10, 12, 0, 12);
            g.gridy++;
            add(capTitle, g);
            g.insets = new Insets(2, 12, 0, 12);
            g.gridy++;
            add(capRow, g);

            g.insets = new Insets(14, 12, 4, 12);
            g.gridy++;
            add(heading(small("ROSTER"), filter), g);
            g.insets = new Insets(0, 12, 0, 12);
            g.gridy++;
            g.weighty = 0.6;
            g.fill = GridBagConstraints.BOTH;
            add(new JScrollPane(rosterTable), g);
            g.weighty = 0;
            g.fill = GridBagConstraints.HORIZONTAL;
            g.insets = new Insets(6, 12, 0, 12);
            g.gridy++;
            add(rightAligned(add), g);

            g.insets = new Insets(10, 12, 4, 12);
            g.gridy++;
            add(heading(sendingTitle, sendingTotal), g);
            g.insets = new Insets(0, 12, 0, 12);
            g.gridy++;
            g.weighty = 0.4;
            g.fill = GridBagConstraints.BOTH;
            add(new JScrollPane(sendingTable), g);
            g.weighty = 0;
            g.fill = GridBagConstraints.HORIZONTAL;
            g.insets = new Insets(6, 12, 12, 12);
            g.gridy++;
            add(rightAligned(takeBack), g);

            combo.addActionListener(e -> {
                TeamDao.Team picked = (TeamDao.Team) combo.getSelectedItem();
                if (!quiet && picked != null && !picked.id().equals(team.id())) teamPicked(this, picked);
            });
            Form.onTyping(filter, () -> roster.setFilter(filter.getText()));
            add.addActionListener(e -> moveSelected(rosterTable, roster, sending));
            takeBack.addActionListener(e -> moveSelected(sendingTable, sending, roster));
            onDoubleClick(rosterTable, () -> moveSelected(rosterTable, roster, sending));
            onDoubleClick(sendingTable, () -> moveSelected(sendingTable, sending, roster));
            rosterTable.getSelectionModel().addListSelectionListener(e -> updateCardButtons());
            sendingTable.getSelectionModel().addListSelectionListener(e -> updateCardButtons());
            showStripe();
            updateCardButtons();
        }

        // switches the card to another team, which empties what it was sending
        void switchTo(TeamDao.Team t) {
            team = t;
            quiet = true;
            combo.select(t.id());
            quiet = false;
            filter.setText("");
            clearPackage();
            showStripe();
            load();
        }

        private void showStripe() {
            Color c;
            try {
                c = team.color() == null ? null : Color.decode(team.color());
            } catch (NumberFormatException e) {
                c = null;
            }
            stripe.setBackground(c == null ? UIManager.getColor("Component.borderColor") : c);
        }

        // Loads the roster for the current team and season in the background. Players already in
        // the deal stay there and are left out of the roster list.
        void load() {
            int mine = ++loadAsked;
            String t = team.id();
            int s = season;
            roster.setAll(List.of(), sending.ids());
            Ui.background(this, () -> ContractDao.activeOnTeam(t, s), list -> {
                if (mine == loadAsked) roster.setAll(list, sending.ids());
                updateCardButtons();
            });
        }

        void clearPackage() {
            List<ActiveContract> back = new ArrayList<>(sending.all);
            sending.setAll(List.of(), List.of());
            roster.putBack(back);
            updateCardButtons();
        }

        private void moveSelected(JTable table, ContractTable from, ContractTable to) {
            int[] rows = table.getSelectedRows();
            if (rows.length == 0) return;
            List<ActiveContract> moving = new ArrayList<>();
            for (int r : rows) moving.add(from.rowAt(r));
            from.removeAll(moving);
            to.putBack(moving);
            table.clearSelection();
            dealChanged();
        }

        private void updateCardButtons() {
            add.setEnabled(rosterTable.getSelectedRowCount() > 0);
            takeBack.setEnabled(sendingTable.getSelectedRowCount() > 0);
        }

        // the season title, the "KC SENDS TO LV" heading and the total under it
        void headings() {
            capTitle.setText(season + " CAP SPACE");
            sendingTitle.setText(team.id() + " SENDS TO " + other(this).team.id());
            long total = sending.all.stream()
                    .mapToLong(a -> a.capNumber() == null ? 0 : a.capNumber()).sum();
            sendingTotal.setText(sending.all.isEmpty() ? ""
                    : Ui.count(sending.all.size(), "player", "players") + " · " + Money.format(total)
                      + " in cap hits");
        }

        // "KC sends 2 players" or "LV sends nobody"
        String sendsText() {
            return team.id() + " sends " + (sending.all.isEmpty() ? "nobody"
                    : Ui.count(sending.all.size(), "player", "players"));
        }

        // The cap space now and after the trade. A null change means the preview refused the
        // deal, so there's no "after" to show.
        void showCap(Long space, Long delta) {
            before.setText(Money.format(space));
            if (space == null || delta == null) {
                after.setText("—");
                change.setText(" ");
                return;
            }
            after.setText(Money.format(space + delta));
            if (delta == 0) {
                change.setForeground(Color.GRAY);
                change.setText("no change");
            } else {
                change.setForeground(delta > 0 ? Ui.OK_GREEN : Ui.ERROR_RED);
                change.setText("(" + Money.signed(delta) + ")");
            }
        }
    }

    // ---- small layout helpers ----

    // a small grey all-caps label, for the headings inside a card
    private static JLabel small(String text) {
        JLabel l = new JLabel(text);
        l.setFont(l.getFont().deriveFont(Font.BOLD, l.getFont().getSize2D() - 1f));
        l.setForeground(Color.GRAY);
        return l;
    }

    private static JPanel row(JComponent... parts) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        p.setOpaque(false);
        // FlowLayout's gap also goes before the first part, so pull the row back to the edge
        p.setBorder(BorderFactory.createEmptyBorder(0, -6, 0, 0));
        for (JComponent c : parts) p.add(c);
        return p;
    }

    // a heading on the left with something lined up on the right of it
    private static JPanel heading(JComponent title, JComponent side) {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.add(title, BorderLayout.WEST);
        p.add(side, BorderLayout.EAST);
        return p;
    }

    private static JPanel rightAligned(JComponent c) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        p.setOpaque(false);
        p.add(c);
        return p;
    }

    private static void setUpTable(JTable table, int selectionMode) {
        table.setSelectionMode(selectionMode);
        table.setRowHeight(table.getRowHeight() + 6);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        DefaultTableCellRenderer money = new DefaultTableCellRenderer();
        money.setHorizontalAlignment(SwingConstants.RIGHT);
        for (int c = 0; c < table.getColumnCount(); c++) {
            if (c == ContractTable.POSITION) {
                table.getColumnModel().getColumn(c).setMaxWidth(60);
            } else if (c > ContractTable.POSITION) {
                table.getColumnModel().getColumn(c).setCellRenderer(money);
                table.getColumnModel().getColumn(c).setPreferredWidth(110);
            }
        }
        table.getColumnModel().getColumn(0).setPreferredWidth(180);
    }

    private static void onDoubleClick(JTable table, Runnable then) {
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && table.rowAtPoint(e.getPoint()) >= 0) then.run();
            }
        });
    }

    // ---- the roster and package tables ----

    // A list of contracts, biggest cap hit first. The roster version can be filtered, and the
    // package version has a column for the dead money each player leaves behind.
    private static final class ContractTable extends AbstractTableModel {

        static final int POSITION = 1;

        private final boolean withDeadMoney;
        private final List<ActiveContract> all = new ArrayList<>();
        // what's showing: all of them, less the filtered-out ones
        private final List<ActiveContract> rows = new ArrayList<>();
        private Map<String, Long> deadMoney = Map.of();
        private String filter = "";

        ContractTable(boolean withDeadMoney) {
            this.withDeadMoney = withDeadMoney;
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return withDeadMoney ? 4 : 3;
        }

        @Override
        public String getColumnName(int column) {
            return switch (column) {
                case 0 -> "Player";
                case POSITION -> "Pos";
                case 2 -> "Cap hit";
                default -> "Dead money";
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            ActiveContract a = rows.get(row);
            return switch (column) {
                case 0 -> a.player();
                case POSITION -> a.position() == null ? "" : a.position();
                case 2 -> Money.format(a.capNumber());
                default -> Money.format(deadMoney.get(a.playerId()));
            };
        }

        ActiveContract rowAt(int row) {
            return rows.get(row);
        }

        List<String> ids() {
            return all.stream().map(ActiveContract::playerId).toList();
        }

        // replaces the whole list, leaving out anyone whose player id is in skip
        void setAll(List<ActiveContract> list, List<String> skip) {
            all.clear();
            for (ActiveContract a : list) {
                if (!skip.contains(a.playerId())) all.add(a);
            }
            refilter();
        }

        // adds players back in cap-hit order
        void putBack(List<ActiveContract> players) {
            all.addAll(players);
            all.sort((x, y) -> Long.compare(capOf(y), capOf(x)));
            refilter();
        }

        void removeAll(List<ActiveContract> players) {
            all.removeAll(players);
            refilter();
        }

        void setFilter(String text) {
            filter = text.trim().toLowerCase(Locale.ROOT);
            refilter();
        }

        void setDeadMoney(Map<String, Long> deadMoney) {
            this.deadMoney = deadMoney;
            if (!rows.isEmpty()) fireTableRowsUpdated(0, rows.size() - 1);
        }

        private void refilter() {
            rows.clear();
            for (ActiveContract a : all) {
                if (filter.isEmpty() || a.player().toLowerCase(Locale.ROOT).contains(filter)
                    || (a.position() != null && a.position().toLowerCase(Locale.ROOT).equals(filter))) {
                    rows.add(a);
                }
            }
            fireTableDataChanged();
        }

        private static long capOf(ActiveContract a) {
            return a.capNumber() == null ? 0 : a.capNumber();
        }
    }
}
