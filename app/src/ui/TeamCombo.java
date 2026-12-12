package ui;

import java.awt.Component;
import java.util.List;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JComboBox;
import javax.swing.JList;
import dao.TeamDao.Team;

// A team dropdown. With "any" turned on, the first entry means "no filter".
public class TeamCombo extends JComboBox<Team> {

    // the team every screen starts on
    public static final String DEFAULT_TEAM = "KC";

    public TeamCombo(List<Team> teams, boolean any) {
        this(teams, any ? "Any team" : null);
    }

    // With a label for blank, the first entry is no team at all, shown as that label.
    public TeamCombo(List<Team> teams, String blank) {
        if (blank != null) addItem(null);
        for (Team t : teams) addItem(t);
        setMaximumRowCount(16);
        setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                          boolean selected, boolean focused) {
                return super.getListCellRendererComponent(list, value == null ? blank : value,
                        index, selected, focused);
            }
        });
    }

    // the selected team's id, or null for "any"
    public String selectedId() {
        Team t = (Team) getSelectedItem();
        return t == null ? null : t.id();
    }

    public void select(String teamId) {
        for (int i = 0; i < getItemCount(); i++) {
            Team t = getItemAt(i);
            if (t != null && t.id().equals(teamId)) {
                setSelectedIndex(i);
                return;
            }
        }
    }
}
