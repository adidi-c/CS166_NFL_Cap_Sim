package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import core.Money;
import core.Rejected;
import core.Session;
import dao.ContractDao;
import dao.ContractDao.ActiveContract;
import dao.ContractDao.YearPay;
import dao.PlayerDao;
import dao.PlayerDao.PlayerForm;
import dao.TeamDao;
import db.Database;
import db.Tx;
import service.CapMoves;
import service.CapMoves.CutResult;
import service.CapMoves.PlayerAsset;
import service.CapMoves.SeasonAmount;
import service.CapMoves.Signing;
import service.CapMoves.SigningYear;

// Transactions tab: sign, cut, trade and restructure. These change the real data, so only admins
// get working buttons. Everyone else can still fill the forms in and look at the previews.
public class TransactionsPanel extends JPanel {

    private static final Integer[] MOVE_SEASONS = CapMoves.MOVE_SEASONS.toArray(new Integer[0]);

    // sizes the player dropdowns, so they don't change width every time they're refilled
    private static final ActiveContract LONG_CHOICE =
            new ActiveContract(0, "", "A reasonably long player name", "WR", 99_999_999L);

    private final boolean admin = Session.isAdmin();
    private List<TeamDao.Team> teams = List.of();

    public TransactionsPanel() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        try {
            teams = TeamDao.all();
        } catch (SQLException e) {
            Ui.error(null, e);
        }

        if (!admin) {
            JLabel banner = new JLabel("Only admins can record real moves. Use the Scenarios tab to try things out.");
            banner.setOpaque(true);
            banner.setBackground(new Color(0xFFF4D6));
            banner.setForeground(new Color(0x5C4400));
            banner.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
            add(banner, BorderLayout.NORTH);
        }

        JTabbedPane tabs = new JTabbedPane();
        CutForm cut = new CutForm();
        TradePanel trade = new TradePanel(teams, admin);
        RestructureForm restructure = new RestructureForm();
        tabs.addTab("Sign", new SignForm());
        tabs.addTab("Cut", cut);
        tabs.addTab("Trade", trade);
        tabs.addTab("Restructure", restructure);
        // a move on another sub-tab changes who these can pick from
        tabs.addChangeListener(e -> {
            if (tabs.getSelectedComponent() == cut) cut.loadPlayers();
            if (tabs.getSelectedComponent() == trade) trade.reload();
            if (tabs.getSelectedComponent() == restructure) restructure.loadPlayers();
        });
        add(tabs, BorderLayout.CENTER);
    }

    // ---- sign ----

    // The form is on the left and the year-by-year preview on the right. The preview comes from
    // CapMoves.preview, the same math sign() uses, so what you see is what gets saved.
    private final class SignForm extends JPanel {

        private final JTextField player = new JTextField(18);
        private final TeamCombo team = new TeamCombo(teams, false);
        private final JComboBox<Integer> firstSeason = new JComboBox<>(MOVE_SEASONS);
        private final JSpinner years = new JSpinner(new SpinnerNumberModel(3, 1, CapMoves.MAX_YEARS, 1));
        private final JTextField total = new JTextField(14);
        private final JTextField bonus = new JTextField("0", 14);
        private final JTextField guaranteed = new JTextField("0", 14);
        private final JComboBox<String> type =
                new JComboBox<>(CapMoves.CONTRACT_TYPES.toArray(new String[0]));
        private final JButton sign = new JButton("Sign");
        private final Form form = new Form();
        private final Form.Field playerField;
        private final Form.Field totalField;
        private final Form.Field bonusField;
        private final Form.Field guaranteedField;
        private final DefaultTableModel preview = readOnlyModel(
                "Season", "Base salary", "Proration", "Cap number", "Guaranteed");
        private final JLabel previewNote = new JLabel(" ");

        private PlayerPicker.Picked picked;
        // whether CapMoves.preview accepts the terms as they are now
        private boolean previewOk;

        SignForm() {
            super(new BorderLayout(16, 0));
            setBorder(BorderFactory.createEmptyBorder(10, 4, 4, 4));
            team.select(TeamCombo.DEFAULT_TEAM);

            JButton find = new JButton("Search...");
            JPanel playerRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            playerRow.add(player);
            playerRow.add(find);
            player.setToolTipText("Type part of a name and press Enter, or type an exact player id");
            // the picked player's name shows under the box, where the hint goes
            playerField = form.text("Player", player, playerRow).rule(t -> {
                if (picked == null) throw new Rejected("Pick a player first.");
            });
            form.row("Team", team);
            form.row("First season", firstSeason);
            form.row("Years", years);
            totalField = money("Total value", total);
            bonusField = money("Signing bonus", bonus);
            guaranteedField = money("Guaranteed", guaranteed);
            form.row("Contract type", type);
            form.row("", sign);
            form.bindSubmit(sign, () -> admin && previewOk);

            JTable table = new JTable(preview);
            alignRight(table);
            JPanel right = new JPanel(new BorderLayout(0, 6));
            right.add(new JLabel("Year by year"), BorderLayout.NORTH);
            right.add(new JScrollPane(table), BorderLayout.CENTER);
            right.add(previewNote, BorderLayout.SOUTH);

            add(top(form.panel()), BorderLayout.WEST);
            add(right, BorderLayout.CENTER);

            find.addActionListener(e -> findPlayer());
            player.addActionListener(e -> findPlayer());
            Form.onTyping(player, () -> setPicked(null));
            for (JTextField f : List.of(total, bonus, guaranteed)) Form.onTyping(f, this::updatePreview);
            years.addChangeListener(e -> updatePreview());
            firstSeason.addActionListener(e -> updatePreview());
            sign.addActionListener(e -> sign());
            updatePreview();
        }

        private Form.Field money(String label, JTextField field) {
            field.setToolTipText("e.g. 30,000,000 or 30M");
            return form.text(label, field).required().money();
        }

        // A full player id picks him straight away. Anything else is a name to look for among
        // the free agents.
        private void findPlayer() {
            String typed = player.getText().trim();
            Ui.background(this, () -> typed.isEmpty() ? null : PlayerDao.get(typed), (PlayerForm exact) -> {
                PlayerPicker.Picked p = exact != null
                        ? new PlayerPicker.Picked(exact.playerId(), exact.fullName())
                        : PlayerPicker.choose(this, typed);
                if (p == null) return;
                player.setText(p.name());
                setPicked(p);
            });
        }

        private void setPicked(PlayerPicker.Picked p) {
            picked = p;
            playerField.hint(p == null ? null : p.name() + " (" + p.playerId() + ")");
            form.check();
        }

        // the terms as typed, or null if any of the amounts is missing or isn't a dollar amount
        private Signing terms() {
            Long totalValue = totalField.amount();
            Long signingBonus = bonusField.amount();
            Long guaranteedValue = guaranteedField.amount();
            if (totalValue == null || signingBonus == null || guaranteedValue == null) return null;
            return new Signing(picked == null ? "" : picked.playerId(), team.selectedId(),
                    (Integer) firstSeason.getSelectedItem(), (Integer) years.getValue(),
                    totalValue, guaranteedValue, signingBonus, (String) type.getSelectedItem());
        }

        private void updatePreview() {
            preview.setRowCount(0);
            previewNote.setForeground(Color.GRAY);
            previewOk = false;
            Signing s = terms();
            if (s == null) {
                previewNote.setText("Fill in the terms to see each season.");
            } else {
                try {
                    long sum = 0;
                    for (SigningYear y : CapMoves.preview(s)) {
                        preview.addRow(new Object[] {y.season(), Money.format(y.baseSalary()),
                                Money.format(y.proratedBonus()), Money.format(y.capNumber()),
                                Money.format(y.guaranteedSalary())});
                        sum += y.capNumber();
                    }
                    previewNote.setText("Cap numbers add up to " + Money.format(sum) + ".");
                    previewOk = true;
                } catch (Rejected e) {
                    previewNote.setForeground(Ui.ERROR_RED);
                    previewNote.setText(e.getMessage());
                }
            }
            // Sign only works with terms the preview accepts
            form.check();
        }

        private void sign() {
            Signing s = terms();
            if (!form.check() || !previewOk || s == null) return;
            String name = picked.name();
            Ui.background(this, () -> recordMove(s.teamId(), s.firstSeason(), c -> CapMoves.sign(c, s)), done -> {
                Ui.ok("Signed " + name + " to " + s.teamId() + ": " + Ui.count(s.years(), "year", "years")
                      + ", " + Money.format(s.totalValue()) + ". "
                      + done.spaceChange(s.teamId(), s.firstSeason()));
                clear();
            });
        }

        private void clear() {
            player.setText("");
            setPicked(null);
            years.setValue(3);
            total.setText("");
            bonus.setText("0");
            guaranteed.setText("0");
            type.setSelectedIndex(0);
            updatePreview();
        }
    }

    // ---- cut ----

    private final class CutForm extends JPanel {

        private final TeamCombo team = new TeamCombo(teams, false);
        private final ContractCombo player = new ContractCombo(this::showPreview);
        private final JComboBox<Integer> season = new JComboBox<>(MOVE_SEASONS);
        private final JRadioButton before = new JRadioButton("Before June 1", true);
        private final JRadioButton after = new JRadioButton("After June 1");
        private final JLabel preview = new JLabel(" ");
        private final JButton cut = new JButton("Cut");

        // previews can come back out of order when the admin clicks around quickly, so each
        // one gets a number and only the newest is shown
        private int previewAsked;

        CutForm() {
            super(new BorderLayout());
            setBorder(BorderFactory.createEmptyBorder(10, 4, 4, 4));
            team.select(TeamCombo.DEFAULT_TEAM);

            ButtonGroup timing = new ButtonGroup();
            timing.add(before);
            timing.add(after);
            JPanel radios = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            radios.add(before);
            radios.add(after);

            Form form = new Form();
            form.row("Team", team);
            form.row("Player", player);
            form.row("Season", season);
            form.row("Timing", radios);
            form.row("Preview", preview);
            form.row("", cut);
            cut.setEnabled(false);

            JPanel left = new JPanel(new BorderLayout());
            left.add(form.panel(), BorderLayout.WEST);
            add(top(left), BorderLayout.CENTER);

            team.addActionListener(e -> loadPlayers());
            season.addActionListener(e -> loadPlayers());
            before.addActionListener(e -> showPreview());
            after.addActionListener(e -> showPreview());
            cut.addActionListener(e -> cut());
            loadPlayers();
        }

        void loadPlayers() {
            player.load(team.selectedId(), (Integer) season.getSelectedItem());
        }

        private void showPreview() {
            ActiveContract who = player.chosen();
            int s = (Integer) season.getSelectedItem();
            boolean postJune1 = after.isSelected();
            int asked = ++previewAsked;
            cut.setEnabled(false);
            if (who == null) {
                preview.setText(player.isLoading() ? "Loading players..."
                        : "No active contracts on this team in " + s + ".");
                return;
            }
            preview.setText("Working it out...");
            Ui.background(this, () -> {
                try (Connection c = Database.get().open()) {
                    return CapMoves.previewCut(c, who.contractId(), s, postJune1);
                }
            }, result -> {
                if (asked != previewAsked) return;
                // what comes off the books this season: his cap hit, less the dead money left behind
                long savings = (who.capNumber() == null ? 0 : who.capNumber()) - chargedIn(result, s);
                preview.setText("Dead money: " + charges(result) + " · cap savings in " + s + ": "
                                + Money.format(savings));
                cut.setEnabled(admin);
            });
        }

        private void cut() {
            ActiveContract who = player.chosen();
            if (who == null) return;
            String t = team.selectedId();
            int s = (Integer) season.getSelectedItem();
            boolean postJune1 = after.isSelected();
            if (!Ui.confirm(this, "Cut " + who.player() + (postJune1 ? " after" : " before")
                                  + " June 1? This changes the real data.")) {
                return;
            }
            Ui.background(this, () -> recordMove(t, s, c -> CapMoves.cut(c, who.contractId(), s, postJune1)), done -> {
                CutResult r = done.result();
                Ui.ok("Cut " + r.player() + " from " + r.team() + ". Dead money: " + charges(r) + ". "
                      + done.spaceChange(t, s));
                loadPlayers();
            });
        }

        // "2026 $34,653,888 · 2027 $182,771,892"
        private static String charges(CutResult r) {
            if (r.deadMoney().isEmpty()) return "none";
            return r.deadMoney().stream()
                    .map(d -> d.season() + " " + Money.format(d.amount()))
                    .collect(Collectors.joining(" · "));
        }

        private static long chargedIn(CutResult r, int season) {
            return r.deadMoney().stream().filter(d -> d.season() == season)
                    .mapToLong(SeasonAmount::amount).sum();
        }
    }

    // ---- restructure ----

    // what the preview needs for one player, season and amount. changes is null until there's an
    // amount the rules accept, and refusal says why they didn't.
    private record Look(List<YearPay> years, List<SeasonAmount> changes, String refusal) {}

    // The choices are on the left, and every remaining year of the contract is on the right with
    // what the restructure would do to its cap number.
    private final class RestructureForm extends JPanel {

        private final TeamCombo team = new TeamCombo(teams, false);
        private final ContractCombo player = new ContractCombo(this::refresh);
        private final JComboBox<Integer> season = new JComboBox<>(MOVE_SEASONS);
        private final JTextField amount = new JTextField(14);
        private final JLabel most = new JLabel(" ");
        private final JButton restructure = new JButton("Restructure");
        private final Form form = new Form().wrapMessagesAt(36);
        private final Form.Field amountField;
        private final DefaultTableModel preview = readOnlyModel(
                "Season", "Cap number now", "Change", "Cap number after");
        private final JLabel previewNote = new JLabel(" ");

        // the chosen contract's base salary in the chosen season, once the preview has loaded it
        private Long base;
        private int baseContract;
        private int baseSeason;
        private int previewAsked;

        RestructureForm() {
            super(new BorderLayout(16, 0));
            setBorder(BorderFactory.createEmptyBorder(10, 4, 4, 4));
            team.select(TeamCombo.DEFAULT_TEAM);
            amount.setToolTipText("e.g. 20,000,000 or 20M");
            most.setForeground(Color.GRAY);
            // wide enough for the biggest hint, so the form doesn't shift as it changes
            Form.sizedFor(most, "max $888,888,888");
            JPanel amountRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            amountRow.add(amount);
            amountRow.add(Box.createHorizontalStrut(10));
            amountRow.add(most);

            form.row("Team", team);
            form.row("Player", player);
            form.row("Season", season);
            amountField = form.text("Amount", amount, amountRow).required().money().rule(this::checkAmount);
            form.row("", restructure);
            form.bindSubmit(restructure, () -> admin && player.chosen() != null && base != null);

            JTable table = new JTable(preview);
            alignRight(table);
            JPanel right = new JPanel(new BorderLayout(0, 6));
            right.add(new JLabel("Cap number by season"), BorderLayout.NORTH);
            right.add(new JScrollPane(table), BorderLayout.CENTER);
            right.add(previewNote, BorderLayout.SOUTH);

            add(top(form.panel()), BorderLayout.WEST);
            add(right, BorderLayout.CENTER);

            team.addActionListener(e -> loadPlayers());
            season.addActionListener(e -> loadPlayers());
            Form.onTyping(amount, this::refresh);
            amount.addActionListener(e -> restructure());
            restructure.addActionListener(e -> restructure());
            loadPlayers();
        }

        void loadPlayers() {
            player.load(team.selectedId(), (Integer) season.getSelectedItem());
        }

        // The same limit CapMoves.restructure() applies, so a refused amount gets its message
        // under the box as it's typed. Until the base salary has loaded there's nothing to check.
        private void checkAmount(String text) throws Rejected {
            if (base != null) {
                CapMoves.checkRestructureAmount(base, (Integer) season.getSelectedItem(), Money.parse(text));
            }
        }

        // redoes the hint and the preview for whatever is on the form right now
        private void refresh() {
            ActiveContract who = player.chosen();
            int s = (Integer) season.getSelectedItem();
            int asked = ++previewAsked;
            preview.setRowCount(0);
            previewNote.setForeground(Color.GRAY);
            if (who == null || who.contractId() != baseContract || s != baseSeason) {
                base = null;
                most.setText(" ");
            }
            form.check();
            if (who == null) {
                previewNote.setText(player.isLoading() ? "Loading players..."
                        : "No active contracts on this team in " + s + ".");
                return;
            }
            previewNote.setText("Working it out...");
            Long value = amountField.amount();
            Ui.background(this, () -> look(who.contractId(), s, value), result -> {
                if (asked == previewAsked) show(who.contractId(), s, value, result);
            });
        }

        // runs in the background
        private Look look(int contractId, int s, Long value) throws SQLException {
            List<YearPay> years = ContractDao.payFrom(contractId, s);
            if (value == null) return new Look(years, null, null);
            try (Connection c = Database.get().open()) {
                return new Look(years, CapMoves.previewRestructure(c, contractId, s, value), null);
            } catch (Rejected e) {
                return new Look(years, null, e.getMessage());
            }
        }

        private void show(int contractId, int s, Long value, Look result) {
            base = result.years().stream().filter(y -> y.season() == s)
                    .mapToLong(YearPay::baseSalary).findFirst().orElse(0);
            baseContract = contractId;
            baseSeason = s;
            most.setText("max " + Money.format(CapMoves.mostConvertible(base)));
            boolean amountOk = form.check();

            Map<Integer, Long> changes = new LinkedHashMap<>();
            if (result.changes() != null) {
                result.changes().forEach(c -> changes.put(c.season(), c.amount()));
            }
            preview.setRowCount(0);
            for (YearPay y : result.years()) {
                Long change = changes.get(y.season());
                Long after = null;
                if (result.changes() != null && y.capNumber() != null) {
                    after = y.capNumber() + (change == null ? 0 : change);
                }
                preview.addRow(new Object[] {y.season(), Money.format(y.capNumber()),
                        change == null ? "—" : Money.signed(change), Money.format(after)});
            }

            if (result.refusal() != null && amountOk) {
                // something the amount box can't see, like no contract year this season
                previewNote.setForeground(Ui.ERROR_RED);
                previewNote.setText(result.refusal());
            } else if (result.changes() != null) {
                previewNote.setText(Money.format(value) + " of " + s + " base salary becomes bonus, spread over "
                        + Ui.count(changes.size(), "season", "seasons") + ".");
            } else {
                previewNote.setText("Enter an amount to see what changes.");
            }
        }

        // Checks the amount against the rules before asking "are you sure", so one that can't be
        // done just gets its message. restructure() checks again under a lock when it records.
        private void restructure() {
            ActiveContract who = player.chosen();
            if (!admin || who == null || !form.check()) return;
            long value = amountField.amount();
            String t = team.selectedId();
            int s = (Integer) season.getSelectedItem();
            Ui.background(this, () -> {
                try (Connection c = Database.get().open()) {
                    return CapMoves.previewRestructure(c, who.contractId(), s, value);
                }
            }, allowed -> {
                if (!Ui.confirm(this, "Restructure " + who.player() + "?\n\n" + Money.format(value) + " of "
                                      + s + " base salary becomes signing bonus.\n\nThis changes the real data.")) {
                    return;
                }
                Ui.background(this, () -> recordMove(t, s, c -> CapMoves.restructure(c, who.contractId(), s, value)),
                        done -> {
                            Ui.ok("Restructured " + who.player() + ": " + Money.format(value) + " in " + s + ". "
                                  + done.spaceChange(t, s));
                            // an empty box and fresh numbers, so the same click can't do it twice
                            amount.setText("");
                            loadPlayers();
                        });
            });
        }
    }

    // ---- shared by the forms ----

    // A dropdown of one team's active contracts, filled in the background. It tells its owner
    // whenever the player showing changes, including when the list empties for a reload.
    private static final class ContractCombo extends JComboBox<ActiveContract> {

        private final Runnable changed;
        private int asked;
        private boolean filling;
        private boolean loading;

        ContractCombo(Runnable changed) {
            this.changed = changed;
            setPrototypeDisplayValue(LONG_CHOICE);
            setMaximumRowCount(20);
            addActionListener(e -> {
                if (!filling) changed.run();
            });
        }

        ActiveContract chosen() {
            return (ActiveContract) getSelectedItem();
        }

        boolean isLoading() {
            return loading;
        }

        // refills the list, keeping the same contract selected if it's still there
        void load(String team, int season) {
            ActiveContract was = chosen();
            int mine = ++asked;
            // the old team's players go right away, so none of them can be picked in the meantime
            loading = true;
            filling = true;
            removeAllItems();
            filling = false;
            changed.run();
            Ui.background(this, () -> ContractDao.activeOnTeam(team, season), list -> {
                if (mine != asked) return;
                filling = true;
                list.forEach(this::addItem);
                for (ActiveContract a : list) {
                    if (was != null && a.contractId() == was.contractId()) setSelectedItem(a);
                }
                filling = false;
                loading = false;
                changed.run();
            });
        }
    }

    // what a move returned, with the team's cap space just before and just after it
    private record Recorded<T>(T result, long spaceBefore, long spaceAfter) {
        String spaceChange(String team, int season) {
            return team + " " + season + " cap space " + Money.format(spaceBefore) + " → "
                   + Money.format(spaceAfter);
        }
    }

    // Runs one move as a transaction and reads the cap space on both sides of it. Call it from a
    // background task, never from the UI thread.
    private static <T> Recorded<T> recordMove(String team, int season, Tx.SqlWork<T> move)
            throws SQLException, Rejected {
        long before = ContractDao.capSummary(team, season).capSpace();
        T result;
        try (Connection c = Database.get().open()) {
            result = Tx.run(c, move);
        }
        return new Recorded<>(result, before, ContractDao.capSummary(team, season).capSpace());
    }

    // keeps a form at its natural height instead of stretching it down the window
    private static JPanel top(JComponent form) {
        JPanel holder = new JPanel(new BorderLayout());
        holder.add(form, BorderLayout.NORTH);
        return holder;
    }

    private static DefaultTableModel readOnlyModel(String... columns) {
        return new DefaultTableModel(columns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
    }

    // everything after the first column is money
    private static void alignRight(JTable table) {
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        for (int c = 1; c < table.getColumnCount(); c++) {
            table.getColumnModel().getColumn(c).setCellRenderer(right);
        }
        table.setFillsViewportHeight(true);
    }
}
