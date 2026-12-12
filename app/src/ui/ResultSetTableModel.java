package ui;

import java.awt.Component;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.swing.JTable;
import javax.swing.JViewport;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import core.Money;

// A table model built from any query result. The column names come from the query, so a report
// file can rename a column with AS and the screen follows.
public class ResultSetTableModel extends AbstractTableModel {

    // a number column is shown as dollars when its name ends like one of these. The files in
    // queries/ name their columns with this list in mind, so check them if it changes
    private static final Pattern MONEY = Pattern.compile(
            "(?i).*(cap|cap_number|cap_hit|salary|bonus|amount|value|apy|money|space|guaranteed"
            + "|committed|over_by|paid|avg)$");

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final String[] labels;
    private final Class<?>[] classes;
    private final boolean[] money;
    private final List<Object[]> rows;

    private ResultSetTableModel(String[] labels, Class<?>[] classes, List<Object[]> rows) {
        this.labels = labels;
        this.classes = classes;
        this.rows = rows;
        this.money = new boolean[labels.length];
        for (int i = 0; i < labels.length; i++) {
            money[i] = Number.class.isAssignableFrom(classes[i]) && MONEY.matcher(labels[i]).matches();
        }
    }

    public static ResultSetTableModel empty() {
        return new ResultSetTableModel(new String[0], new Class<?>[0], new ArrayList<>());
    }

    // reads every row; fine for us since every screen limits how many rows come back
    public static ResultSetTableModel of(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        int n = md.getColumnCount();
        String[] labels = new String[n];
        Class<?>[] classes = new Class<?>[n];
        for (int i = 0; i < n; i++) {
            labels[i] = md.getColumnLabel(i + 1);
            classes[i] = javaType(md.getColumnType(i + 1), md.getColumnTypeName(i + 1));
        }
        List<Object[]> rows = new ArrayList<>();
        while (rs.next()) {
            Object[] row = new Object[n];
            for (int i = 0; i < n; i++) {
                row[i] = read(rs, i + 1, classes[i]);
            }
            rows.add(row);
        }
        return new ResultSetTableModel(labels, classes, rows);
    }

    private static Class<?> javaType(int sqlType, String typeName) {
        return switch (sqlType) {
            case Types.BIGINT -> Long.class;
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT -> Integer.class;
            case Types.NUMERIC, Types.DECIMAL, Types.DOUBLE, Types.REAL, Types.FLOAT -> BigDecimal.class;
            case Types.BOOLEAN, Types.BIT -> Boolean.class;
            case Types.DATE -> LocalDate.class;
            case Types.TIMESTAMP_WITH_TIMEZONE -> OffsetDateTime.class;
            case Types.TIMESTAMP -> "timestamptz".equals(typeName) ? OffsetDateTime.class : LocalDateTime.class;
            default -> String.class;
        };
    }

    private static Object read(ResultSet rs, int col, Class<?> type) throws SQLException {
        Object v;
        if (type == Long.class) v = rs.getLong(col);
        else if (type == Integer.class) v = rs.getInt(col);
        else if (type == BigDecimal.class) v = rs.getBigDecimal(col);
        else if (type == Boolean.class) v = rs.getBoolean(col);
        else if (type == String.class) v = rs.getString(col);
        else v = rs.getObject(col, type);
        return rs.wasNull() ? null : v;
    }

    // Keeps the first n rows. Returns true if anything was dropped, which is how a search that
    // asks for limit + 1 rows finds out there were more matches.
    public boolean trimTo(int n) {
        if (rows.size() <= n) return false;
        rows.subList(n, rows.size()).clear();
        fireTableDataChanged();
        return true;
    }

    public boolean isMoney(int col) {
        return money[col];
    }

    public Object get(int row, String label) {
        for (int i = 0; i < labels.length; i++) {
            if (labels[i].equals(label)) return rows.get(row)[i];
        }
        throw new IllegalArgumentException("no column " + label);
    }

    @Override
    public int getRowCount() {
        return rows.size();
    }

    @Override
    public int getColumnCount() {
        return labels.length;
    }

    // "biggest_cap_hit" shows as "Biggest cap hit"
    @Override
    public String getColumnName(int col) {
        String s = labels[col].replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    @Override
    public Class<?> getColumnClass(int col) {
        return classes[col];
    }

    @Override
    public Object getValueAt(int row, int col) {
        return rows.get(row)[col];
    }

    // Puts the model in a table with sorting, dollar formatting, "—" for nulls and sensible widths.
    public static void install(JTable table, ResultSetTableModel model) {
        table.setModel(model);
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);

        DefaultTableCellRenderer cells = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected,
                                                           boolean focused, int row, int column) {
                int col = t.convertColumnIndexToModel(column);
                String text;
                if (value == null) text = "—";
                else if (model.isMoney(col)) text = Money.format((Number) value);
                else if (value instanceof OffsetDateTime odt) text = odt.toLocalDateTime().format(WHEN);
                else if (value instanceof LocalDateTime ldt) text = ldt.format(WHEN);
                else text = value.toString();
                super.getTableCellRendererComponent(t, text, selected, focused, row, column);
                setHorizontalAlignment(value instanceof Number || model.isMoney(col)
                        ? SwingConstants.RIGHT : SwingConstants.LEFT);
                return this;
            }
        };
        for (int i = 0; i < model.getColumnCount(); i++) {
            if (model.getColumnClass(i) != Boolean.class) {
                table.getColumnModel().getColumn(i).setCellRenderer(cells);
            }
        }
        sizeColumns(table);
        fitWidth(table);
        // re-fit whenever the table's scroll pane changes size
        if (table.getClientProperty("fitsWidth") == null && table.getParent() instanceof JViewport vp) {
            table.putClientProperty("fitsWidth", true);
            vp.addComponentListener(new ComponentAdapter() {
                @Override
                public void componentResized(ComponentEvent e) {
                    fitWidth(table);
                }
            });
        }
    }

    // Stretch the columns to fill the space when they fit, otherwise keep their widths and let
    // the table scroll sideways, so narrow tables don't squash every value into "$448,00...".
    private static void fitWidth(JTable table) {
        int wanted = 0;
        for (int c = 0; c < table.getColumnCount(); c++) {
            wanted += table.getColumnModel().getColumn(c).getPreferredWidth();
        }
        int room = table.getParent() instanceof JViewport vp ? vp.getWidth() : Integer.MAX_VALUE;
        table.setAutoResizeMode(room >= wanted ? JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS : JTable.AUTO_RESIZE_OFF);
    }

    // width = the widest of the header and the first 50 rows, within reason
    private static void sizeColumns(JTable table) {
        for (int c = 0; c < table.getColumnCount(); c++) {
            TableColumn column = table.getColumnModel().getColumn(c);
            Component header = table.getTableHeader().getDefaultRenderer()
                    .getTableCellRendererComponent(table, column.getHeaderValue(), false, false, -1, c);
            int width = header.getPreferredSize().width;
            for (int r = 0; r < Math.min(50, table.getRowCount()); r++) {
                Component cell = table.prepareRenderer(table.getCellRenderer(r, c), r, c);
                width = Math.max(width, cell.getPreferredSize().width);
            }
            column.setPreferredWidth(Math.min(width + 16, 320));
        }
    }
}
