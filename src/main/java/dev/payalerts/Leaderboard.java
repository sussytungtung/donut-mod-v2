package dev.payalerts;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Total paid to you by each player, saved between sessions. */
public final class Leaderboard {
    public record Entry(String name, double total) {}

    private final Map<String, Double> totals = new HashMap<>();
    private final Path file;

    /** A null file keeps the board in memory only (used for the demo). */
    public Leaderboard(Path file) {
        this.file = file;
        if (file == null || !Files.exists(file)) return;
        try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Properties p = new Properties();
            p.load(in);
            for (String name : p.stringPropertyNames()) totals.put(name, Double.parseDouble(p.getProperty(name)));
        } catch (IOException | IllegalArgumentException e) {
            System.err.println("[Donut Pay Alerts] Could not read leaderboard: " + e);
            // keep the unreadable file so the next save does not destroy it
            try { Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING); }
            catch (IOException ignored) { }
        }
    }

    public void add(String name, double amount) {
        totals.merge(name, amount, Double::sum);
        if (file == null) return;
        Properties p = new Properties();
        totals.forEach((k, v) -> p.setProperty(k, Double.toString(v)));
        try (Writer out = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            p.store(out, "Donut Pay Alerts leaderboard");
        } catch (IOException e) {
            System.err.println("[Donut Pay Alerts] Could not save leaderboard: " + e);
        }
    }

    public List<Entry> top() {
        List<Entry> list = new ArrayList<>();
        totals.forEach((k, v) -> list.add(new Entry(k, v)));
        list.sort(Comparator.comparingDouble(Entry::total).reversed().thenComparing(Entry::name));
        return list;
    }

    /** 1 is the top payer, 0 means not on the board. */
    public int place(String name) {
        List<Entry> list = top();
        for (int i = 0; i < list.size(); i++) if (list.get(i).name().equals(name)) return i + 1;
        return 0;
    }

    public double total(String name) { return totals.getOrDefault(name, 0.0); }

    public static String rank(double total) {
        if (total >= 1e9) return "LEGEND";
        if (total >= 200e6) return "WHALE";
        if (total >= 50e6) return "BIG SPENDER";
        if (total >= 10e6) return "GIFT GIVER";
        return "SUPPORTER";
    }
}
