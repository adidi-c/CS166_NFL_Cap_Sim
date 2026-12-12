package ui;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.UIManager;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.JTextComponent;
import core.Money;
import core.Rejected;

// A form laid out as rows of label and field, where text fields can carry rules.
//
//   Form f = new Form();
//   Form.Field total = f.text("Total value", totalBox).money().required();
//   f.row("Team", teamCombo);
//   f.bindSubmit(signButton, () -> admin);
//   panel.add(f.panel());
//
// The rules are checked on every keystroke. A field that breaks one gets FlatLaf's red outline
// and the reason next to it, and the bound button stays disabled until every rule passes. This
// only catches typing mistakes: CapMoves and the DAOs still check the real rules when the
// button is pressed, and the database is the backstop after that.
public final class Form {

    // A check on a field's text, which is already trimmed ("" when the box is empty). It throws
    // with the message to show, or returns quietly if the text is fine.
    @FunctionalInterface
    public interface Rule {
        void check(String text) throws Rejected;
    }

    private final boolean beside;
    private final JPanel panel = new JPanel(new GridBagLayout());
    private final GridBagConstraints g = new GridBagConstraints();
    private final List<Field> fields = new ArrayList<>();
    private int messageColumns;
    private JButton submit;
    private BooleanSupplier submitAlso = () -> true;
    private boolean active = true;

    // each field's message goes on its own line under the field
    public Form() {
        this(false);
    }

    private Form(boolean beside) {
        this.beside = beside;
        g.insets = beside ? new Insets(2, 0, 2, 6) : new Insets(3, 0, 3, 8);
        g.anchor = GridBagConstraints.WEST;
        g.gridy = 0;
    }

    // each field's message goes in a third column, to the right of the field
    public static Form beside() {
        return new Form(true);
    }

    // Wraps messages at about this many characters instead of letting a long one stretch the form.
    // Call it before adding fields.
    public Form wrapMessagesAt(int columns) {
        messageColumns = columns;
        return this;
    }

    public JPanel panel() {
        return panel;
    }

    // a row with no rules, for combos, spinners, buttons and plain labels
    public void row(String label, JComponent component) {
        g.gridx = 0;
        panel.add(new JLabel(label), g);
        g.gridx = 1;
        panel.add(component, g);
        g.gridy++;
    }

    public Field text(String label, JTextField field) {
        return text(label, field, field);
    }

    // a field that sits inside something bigger, like a box with a Search button next to it
    public Field text(String label, JTextField field, JComponent shown) {
        g.gridx = 0;
        panel.add(new JLabel(label), g);
        g.gridx = 1;
        panel.add(shown, g);
        JTextArea message = messageArea();
        if (beside) {
            g.gridx = 2;
        } else {
            g.gridy++;
        }
        panel.add(message, g);
        g.gridy++;

        Field f = new Field(field, message);
        fields.add(f);
        onTyping(field, this::check);
        f.show(null);
        return f;
    }

    // Keeps the button disabled unless every field passes and also says yes. also is for what the
    // fields can't see, like whether a player has been picked; call check() when it changes.
    public void bindSubmit(JButton button, BooleanSupplier also) {
        submit = button;
        submitAlso = also;
        check();
    }

    // Off, the form shows its hints instead of any problems and the button stays disabled, e.g.
    // while the Players tab is only showing a player rather than editing one.
    public void setActive(boolean on) {
        active = on;
        check();
    }

    // Checks every field, shows what's wrong, and enables or disables the button. Returns true if
    // the form can be submitted.
    public boolean check() {
        boolean ok = active;
        for (Field f : fields) {
            String problem = active ? f.problem() : null;
            f.show(problem);
            if (problem != null) ok = false;
        }
        if (submit != null) submit.setEnabled(ok && submitAlso.getAsBoolean());
        return ok;
    }

    private JTextArea messageArea() {
        JTextArea message = messageColumns > 0 ? wrappedText(2, messageColumns) : wrappedText(0, 0);
        message.setLineWrap(messageColumns > 0);
        message.setFont(smaller(UIManager.getFont("Label.font")));
        return message;
    }

    // One text field and its rules. The rules run in the order they were added, and the first
    // one that fails is the message shown.
    public final class Field {

        private final JTextField field;
        private final JTextArea message;
        private final List<Rule> rules = new ArrayList<>();
        private String hint = "";
        private String shown;

        private Field(JTextField field, JTextArea message) {
            this.field = field;
            this.message = message;
        }

        public JTextField field() {
            return field;
        }

        public Field required() {
            rules.add(t -> {
                if (t.isEmpty()) throw new Rejected("Required");
            });
            return this;
        }

        // the length in characters, when there's anything there; min 0 means only a maximum
        public Field length(int min, int max) {
            rules.add(t -> {
                if (t.isEmpty() || t.length() >= min && t.length() <= max) return;
                throw new Rejected(min <= 0 ? max + " characters at most"
                                            : "Has to be " + min + "–" + max + " characters");
            });
            return this;
        }

        // a whole number in a range, when there's anything there
        public Field intRange(int min, int max) {
            rules.add(t -> {
                if (t.isEmpty()) return;
                int v;
                try {
                    v = Integer.parseInt(t);
                } catch (NumberFormatException e) {
                    throw new Rejected("Has to be a whole number");
                }
                if (v < min || v > max) throw new Rejected("Has to be " + min + "–" + max);
            });
            return this;
        }

        // a dollar amount Money.parse understands, when there's anything there
        public Field money() {
            rules.add(t -> {
                if (t.isEmpty()) return;
                try {
                    Money.parse(t);
                } catch (IllegalArgumentException e) {
                    throw new Rejected(e.getMessage());
                }
            });
            return this;
        }

        // Any other check. It runs even on an empty box, so put required() first if empty
        // should get "Required" instead.
        public Field rule(Rule rule) {
            rules.add(rule);
            return this;
        }

        // gray text shown in the message spot while nothing is wrong
        public Field hint(String text) {
            hint = text == null ? "" : text;
            show(shown);
            return this;
        }

        // the trimmed text, or null if the box is empty
        public String value() {
            String t = field.getText().trim();
            return t.isEmpty() ? null : t;
        }

        // the dollar amount, or null if the box is empty or isn't one
        public Long amount() {
            try {
                return value() == null ? null : Money.parse(value());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        // the number, or null if the box is empty or isn't a whole number
        public Integer integer() {
            try {
                return value() == null ? null : Integer.valueOf(value());
            } catch (NumberFormatException e) {
                return null;
            }
        }

        // what's wrong with the text right now, or null; a disabled field is never wrong
        private String problem() {
            if (!field.isEnabled()) return null;
            String t = field.getText().trim();
            for (Rule r : rules) {
                try {
                    r.check(t);
                } catch (Rejected e) {
                    return e.getMessage();
                }
            }
            return null;
        }

        private void show(String problem) {
            shown = problem;
            if (problem == null) {
                message.setText(hint.isEmpty() ? " " : hint);
                message.setForeground(Color.GRAY);
                field.putClientProperty("JComponent.outline", null);
            } else {
                message.setText(problem);
                message.setForeground(Ui.ERROR_RED);
                field.putClientProperty("JComponent.outline", "error");
            }
        }
    }

    // ---- small things every form and dialog needs ----

    // runs then after every change to the text, typed or set from code
    public static void onTyping(JTextComponent field, Runnable then) {
        field.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent e) {
                then.run();
            }

            @Override
            public void removeUpdate(DocumentEvent e) {
                then.run();
            }

            @Override
            public void changedUpdate(DocumentEvent e) {
                then.run();
            }
        });
    }

    // The OK and Cancel buttons under the body, Enter for OK, Escape for Cancel, then sized and
    // centred on its owner.
    public static void dialogButtons(JDialog dialog, JComponent body, JButton ok) {
        JButton cancel = new JButton("Cancel");
        cancel.addActionListener(e -> dialog.dispose());
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.add(ok);
        buttons.add(cancel);

        JPanel content = new JPanel(new BorderLayout(0, 12));
        content.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        content.add(body, BorderLayout.CENTER);
        content.add(buttons, BorderLayout.SOUTH);
        dialog.setContentPane(content);

        dialog.getRootPane().setDefaultButton(ok);
        closeOnEscape(dialog);
        dialog.pack();
        dialog.setLocationRelativeTo(dialog.getOwner());
    }

    public static void closeOnEscape(JDialog dialog) {
        dialog.getRootPane().registerKeyboardAction(e -> dialog.dispose(),
                KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), JComponent.WHEN_IN_FOCUSED_WINDOW);
    }

    // Makes a label as wide as the widest text it will show, so the form around it doesn't
    // shift as the text changes.
    public static void sizedFor(JLabel label, String widest) {
        label.setPreferredSize(new JLabel(widest).getPreferredSize());
    }

    // text that wraps like a paragraph and looks like a label
    public static JTextArea wrappedText(int rows, int columns) {
        JTextArea text = new JTextArea(rows, columns);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setEditable(false);
        text.setFocusable(false);
        text.setOpaque(false);
        text.setBorder(null);
        return text;
    }

    private static Font smaller(Font f) {
        return f.deriveFont(Font.PLAIN, f.getSize2D() - 1f);
    }
}
