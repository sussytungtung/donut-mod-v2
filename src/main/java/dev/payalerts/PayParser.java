package dev.payalerts;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads DonutSMP lines such as "Steve paid you $ 7.4M". */
public final class PayParser {
    public record Payment(String name, double amount) {}

    // Must match the whole line, so player chat cannot fake an alert.
    private static final Pattern LINE = Pattern.compile(
            "^(\\.?[A-Za-z0-9_]{1,16}) paid you \\$ ?([0-9][0-9,]*(?:\\.[0-9]+)?) ?([KMBTkmbt]?)\\.?$");

    public static Payment parse(String raw) {
        Matcher m = LINE.matcher(raw.replaceAll("§.", "").trim());
        if (!m.matches()) return null;
        double value = Double.parseDouble(m.group(2).replace(",", ""));
        switch (m.group(3).toUpperCase()) {
            case "K" -> value *= 1e3;
            case "M" -> value *= 1e6;
            case "B" -> value *= 1e9;
            case "T" -> value *= 1e12;
            default -> { }
        }
        return new Payment(m.group(1), value);
    }

    /** 0 = no alert, 1 = 1M, 2 = 5M, 3 = 10M, 4 = 25M, then +1 every 15M. */
    public static int tier(double amount) {
        if (amount < 1e6) return 0;
        if (amount < 5e6) return 1;
        if (amount < 10e6) return 2;
        if (amount < 25e6) return 3;
        return 4 + (int) Math.min(1000, (amount - 25e6) / 15e6);
    }
}
