package core;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Formats and parses dollar amounts. Everything in the database is whole dollars.
public final class Money {

    private static final Pattern INPUT =
            Pattern.compile("\\$?\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kKmM]?)");

    private Money() {}

    public static String format(Long v) {
        if (v == null) return "—";
        String digits = NumberFormat.getIntegerInstance(Locale.US).format(Math.abs(v));
        // a real minus sign, so negative cap space is easy to spot
        return (v < 0 ? "−$" : "$") + digits;
    }

    public static String format(Number n) {
        if (n == null) return "—";
        if (n instanceof BigDecimal b) return format(b.setScale(0, RoundingMode.HALF_UP).longValueExact());
        return format(n.longValue());
    }

    // "+$4,000,000" or "−$16,000,000", for a change in a cap number or in cap space
    public static String signed(long change) {
        return (change > 0 ? "+" : "") + format(change);
    }

    // Accepts 34653888, 34,653,888, $34,653,888, 34.65M or 750K. No negatives.
    public static long parse(String s) {
        if (s == null || s.isBlank()) throw new IllegalArgumentException("Enter a dollar amount.");
        Matcher m = INPUT.matcher(s.trim());
        if (!m.matches()) throw new IllegalArgumentException("Not a dollar amount");
        BigDecimal number = new BigDecimal(m.group(1).replace(",", ""));
        switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "k" -> number = number.multiply(BigDecimal.valueOf(1_000));
            case "m" -> number = number.multiply(BigDecimal.valueOf(1_000_000));
            default -> { }
        }
        try {
            return number.setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("That amount is too big");
        }
    }
}
