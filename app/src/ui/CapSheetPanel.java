package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.sql.SQLException;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.UIManager;
import core.Money;
import core.Session;
import dao.ContractDao;
import dao.ContractDao.CapSummary;
import dao.TeamDao;
import dao.TeamDao.Team;

// Cap Sheet tab: one team's cap for one season. The headline is OverTheCap's published cap space,
// since that's the number people know. Our own number sits next to it, labeled, because it can
// differ: OTC counts things we don't store (incentives, minimum salary rules, ...).
public class CapSheetPanel extends JPanel {

    private final TeamCombo team;
    private final JComboBox<Integer> season = new JComboBox<>();
    private final JTable contracts = new JTable();
    private final JTable dead = new JTable();
    private final JLabel contractsTitle = new JLabel(" ");
    private final JLabel deadTitle = new JLabel(" ");

    private final Tile salaryCap = new Tile("Salary cap");
    private final Tile adjustedCap = new Tile("Adjusted cap");
    private final Tile activeCap = new Tile("Active contracts");
    private final Tile deadMoney = new Tile("Dead money");
    private final Tile otcSpace = new Tile("Cap space (OTC)");
    private final Tile ourSpace = new Tile("Cap space (our contracts)");
    private final List<Tile> tiles = List.of(salaryCap, adjustedCap, activeCap, deadMoney, otcSpace, ourSpace);

    public CapSheetPanel() {
        super(new BorderLayout(0, 8));
        setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        List<Team> teams = List.of();
        try {
            teams = TeamDao.all();
            for (int s : TeamDao.capSeasons()) season.addItem(s);
        } catch (SQLException e) {
            Ui.error(null, e);
        }
        team = new TeamCombo(teams, false);
        team.select(TeamCombo.DEFAULT_TEAM);
        season.setSelectedItem(Session.CURRENT_SEASON);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        top.add(new JLabel("Team"));
        top.add(team);
        top.add(new JLabel("Season"));
        top.add(season);

        ourSpace.setToolTipText("<html>Worked out from the contract years in our database.<br>"
                + "It can differ from OverTheCap's number, because OTC includes things we<br>"
                + "don't store (incentives, minimum-salary rules, ...).</html>");
        JPanel tileRow = new JPanel(new GridLayout(1, tiles.size(), 8, 0));
        tiles.forEach(tileRow::add);

        JPanel north = new JPanel(new BorderLayout(0, 10));
        north.add(top, BorderLayout.NORTH);
        north.add(tileRow, BorderLayout.CENTER);
        add(north, BorderLayout.NORTH);

        JPanel contractsPane = new JPanel(new BorderLayout(0, 4));
        contractsPane.add(contractsTitle, BorderLayout.NORTH);
        contractsPane.add(new JScrollPane(contracts), BorderLayout.CENTER);
        JPanel deadPane = new JPanel(new BorderLayout(0, 4));
        deadPane.add(deadTitle, BorderLayout.NORTH);
        deadPane.add(new JScrollPane(dead), BorderLayout.CENTER);

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, contractsPane, deadPane);
        split.setResizeWeight(0.8);
        split.setBorder(null);
        add(split, BorderLayout.CENTER);

        team.addActionListener(e -> reload());
        season.addActionListener(e -> reload());
        reload();
    }

    private record Loaded(CapSummary summary, ResultSetTableModel sheet, ResultSetTableModel dead) {}

    private void reload() {
        String t = team.selectedId();
        Integer s = (Integer) season.getSelectedItem();
        if (t == null || s == null) return;
        Ui.background(this,
                () -> new Loaded(ContractDao.capSummary(t, s), ContractDao.capSheet(t, s),
                                 ContractDao.deadMoney(t, s)),
                this::show);
    }

    private void show(Loaded l) {
        CapSummary c = l.summary();
        if (c == null) {
            tiles.forEach(t -> t.set(null));
        } else {
            salaryCap.setCaption(c.projected() ? "Salary cap (projected)" : "Salary cap");
            salaryCap.set(c.salaryCap());
            adjustedCap.set(c.adjustedCap());
            activeCap.set(c.activeCap());
            deadMoney.set(c.deadMoney());
            // only 2026 and 2027 have an OTC report; otherwise our number is the best we have
            if (c.reportedCapSpace() != null) {
                otcSpace.setCaption("Cap space (OTC)");
                otcSpace.set(c.reportedCapSpace());
            } else {
                otcSpace.setCaption("Cap space (our estimate)");
                otcSpace.set(c.capSpace());
            }
            otcSpace.headline();
            ourSpace.set(c.capSpace());
        }
        ResultSetTableModel.install(contracts, l.sheet());
        ResultSetTableModel.install(dead, l.dead());
        contractsTitle.setText(l.sheet().getRowCount() + " players under contract");
        // OTC only publishes a team total for dead money, so for 2026-27 the tile above can show
        // dead money even when we have no per-player rows for it
        if (l.dead().getRowCount() == 0 && c != null && c.deadMoney() > 0) {
            deadTitle.setText("No per-player dead money recorded for this season. The "
                    + Money.format(c.deadMoney()) + " above is OverTheCap's team total, which isn't broken down by player.");
        } else {
            deadTitle.setText("Dead money charged this season");
        }
    }

    // a caption with a big number under it
    private static final class Tile extends JPanel {
        private final JLabel caption = new JLabel();
        private final JLabel value = new JLabel("—");

        Tile(String text) {
            super(new BorderLayout(0, 2));
            setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(UIManager.getColor("Component.borderColor"), 1, true),
                    BorderFactory.createEmptyBorder(8, 10, 8, 10)));
            caption.setText(text);
            caption.setForeground(Color.GRAY);
            value.setFont(value.getFont().deriveFont(Font.PLAIN, value.getFont().getSize2D() + 5f));
            add(caption, BorderLayout.NORTH);
            add(value, BorderLayout.CENTER);
        }

        void setCaption(String text) {
            caption.setText(text);
        }

        void set(Long v) {
            value.setText(Money.format(v));
            value.setForeground(v != null && v < 0 ? Ui.ERROR_RED : UIManager.getColor("Label.foreground"));
        }

        void headline() {
            value.setFont(value.getFont().deriveFont(Font.BOLD));
        }

        @Override
        public void setToolTipText(String text) {
            super.setToolTipText(text);
            caption.setToolTipText(text);
            value.setToolTipText(text);
        }
    }
}
