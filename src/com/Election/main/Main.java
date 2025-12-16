package com.Election.main;
import java.nio.file.Path;
import java.util.Scanner;

import com.Election.entity.ElectionAggregator;

/** Simple CLI per spec */
public class Main {
    public static void main(String[] args) throws Exception {
        System.out.println("Election Result Aggregator — commands: load <csv>, aggregate, winners, export, quit");
        Scanner sc = new Scanner(System.in);
        ElectionAggregator agg = new ElectionAggregator();
        boolean loaded = false, aggregated = false;
        while (true) {
            System.out.print("> ");
            if (!sc.hasNextLine()) break;
            String line = sc.nextLine().trim();
            if (line.isEmpty()) continue;
            String[] p = line.split("\s+", 2);
            String cmd = p[0].toLowerCase();
            switch (cmd) {
                case "load":
                    if (p.length < 2) {
                        System.out.println("Usage: load <votes.csv>");
                        break;
                    }
                    agg.load(Path.of(p[1].trim()));
                    loaded = true;
                    aggregated = false;
                    System.out.println("Loaded.");
                    break;
                case "aggregate":
                    if (!loaded) {
                        System.out.println("Load first.");
                        break;
                    }
                    agg.aggregate();
                    aggregated = true;
                    System.out.println("Aggregated.");
                    break;
                case "winners":
                    if (!aggregated) {
                        System.out.println("Run 'aggregate' first.");
                        break;
                    }
                    agg.exportWinners(Path.of("winners.txt"), true);
                    System.out.println("Wrote winners -> winners.txt (append)");
                    break;
                case "export":
                    if (!aggregated) {
                        System.out.println("Run 'aggregate' first.");
                        break;
                    }
                    agg.exportSummaries(Path.of("constituency_summary.csv"), true);
                    agg.printConstituencySummary();
                    agg.exportAudit(Path.of("audit.txt"), true);
                    System.out.println("Exported: constituency_summary.csv, audit.txt (append)");
                    break;
                case "quit":
                case "exit":
                    System.out.println("Bye.");
                    return;
                default:
                    System.out.println("Unknown command: " + cmd);
            }
        }
    }
}