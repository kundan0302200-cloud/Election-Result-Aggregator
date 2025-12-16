package com.Election.entity;

import com.Election.exception.MalformedVoteRowException;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class ElectionAggregator extends AggregationJob {

    interface TieBreakStrategy {
        String chooseWinner(Set < String > tiedParties);
    }
    static class AlphabeticalTieBreak implements TieBreakStrategy {
        public String chooseWinner(Set < String > tied) {
            return tied.stream().sorted().findFirst().orElse("");
        }
    }
    interface Rule {
        void apply(List < BoothResult > rows, List < String > audit) throws MalformedVoteRowException;
    }
    abstract static class ValidationRule implements Rule {
        private ValidationRule next;
        public ValidationRule link(ValidationRule n) {
            this.next = n;
            return n;
        }
        public final void apply(List < BoothResult > rows, List < String > audit) throws MalformedVoteRowException {
            validate(rows, audit);
            if (next != null) next.apply(rows, audit);
        }
        protected abstract void validate(List < BoothResult > rows, List < String > audit) throws MalformedVoteRowException;
        protected void log(List < String > a, String level, String msg) {
            a.add(level + " " + msg);
        }
    }
    static class MissingFieldsRule extends ValidationRule {

        @Override
        protected void validate(List < BoothResult > rows, List < String > audit) throws MalformedVoteRowException {
            // TODO Auto-generated method stub
            for (BoothResult r: rows) {
                if (isBlank(r.booth) || isBlank(r.constituency) || isBlank(r.party))
                    throw new MalformedVoteRowException("Missing field: " + r.booth + "," + r.constituency + "," + r.party);
            }
            log(audit, "INFO", "MissingFieldsRule passed");
        }
        private boolean isBlank(String s) {
            return s == null || s.trim().isEmpty();
        }
    }
    static class RegisteredVsVotesRule extends ValidationRule {
        @Override protected void validate(List < BoothResult > rows, List < String > audit) throws MalformedVoteRowException {
            Map < String, Integer > boothVotes = new HashMap < > ();
            Map < String, Integer > boothReg = new HashMap < > ();
            for (BoothResult r: rows) {
                boothVotes.merge(r.booth, r.votes, Integer::sum);
                boothReg.merge(r.booth, r.registered, Math::max);
            }
            for (String b: boothVotes.keySet()) {
                if (boothVotes.get(b) > boothReg.getOrDefault(b, 0))
                    throw new MalformedVoteRowException("Votes exceed registered at booth " + b);


            }
            log(audit, "INFO", "RegisteredVsVotesRule passed");
        }
    }

    private final List < String > audit = new ArrayList < > ();
    private final List < BoothResult > rows = new ArrayList < > ();

    private final Map < String, Map < String, Integer >> constituencyPartyVotes = new LinkedHashMap < > ();
    private final Map < String, Integer > constituencyRegistered = new LinkedHashMap < > ();
    private final Map < String, ConstituenceySummary > summaries = new LinkedHashMap < > ();

    private TieBreakStrategy tieBreak = new AlphabeticalTieBreak();

    public void setTieBreak(TieBreakStrategy s) {
        this.tieBreak = s;
    }

    @Override
    public void load(Path csvPath) throws IOException {
        audit.add("INFO Loading CSV: " + csvPath.toAbsolutePath());
        try (BufferedReader br = Files.newBufferedReader(csvPath, StandardCharsets.UTF_8)) {
            String header = br.readLine();
            if (header == null) throw new MalformedVoteRowException("Empty CSV");
            String line;
            int ln = 1;
            while ((line = br.readLine()) != null) {
                ln++;
                if (line.trim().isEmpty()) continue;
                List < String > c = parseCsv(line);
                if (c.size() < 5) throw new MalformedVoteRowException("Line " + ln + ": need 5 cols");
                rows.add(new BoothResult(c.get(0).trim(), c.get(1).trim(), c.get(2).trim(), parseInt(c.get(3).trim(), ln, "votes"), parseInt(c.get(4).trim(), ln, "registered")));
            }
        } catch (MalformedVoteRowException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
        }
       
        ValidationRule chain = new MissingFieldsRule();
        chain.link(new RegisteredVsVotesRule()).link(new DuplicateEntryRule());
        try {
            chain.apply(rows, audit);
        } catch (MalformedVoteRowException e) {
            // TODO Auto-generated catch block
            e.printStackTrace();
        }
        audit.add("INFO Loaded rows: " + rows.size());
    }



    @Override
    public void aggregate() {
        // TODO Auto-generated method stub
        audit.add("INFO Aggregating");
        
        for (BoothResult r: rows) {
            constituencyPartyVotes.computeIfAbsent(r.constituency, k -> new LinkedHashMap < > ()).merge(r.party, r.votes, Integer::sum);
            constituencyRegistered.merge(r.constituency, r.registered, Integer::sum);
        }
        
        for (String cons: constituencyPartyVotes.keySet()) {
            Map < String, Integer > byParty = constituencyPartyVotes.get(cons);
            int totalVotes = byParty.values().stream().mapToInt(Integer::intValue).sum();
            int totalReg = constituencyRegistered.getOrDefault(cons, 0);
            double turnout = totalReg == 0 ? 0.0 : (double) totalVotes / totalReg; // Σvotes / Σregistered

            // ranking
            List < Map.Entry < String, Integer >> sorted = byParty.entrySet().stream()
                .sorted(Map.Entry. < String, Integer > comparingByValue().reversed())
                .collect(Collectors.toList());

            String winner = "";
            int margin = 0;
            if (!sorted.isEmpty()) {
                int topVotes = sorted.get(0).getValue();
                Set < String > tied = byParty.entrySet().stream().filter(e -> e.getValue() == topVotes).map(Map.Entry::getKey).collect(Collectors.toCollection(LinkedHashSet::new));
                if (tied.size() > 1) {
                    winner = tieBreak.chooseWinner(tied); // Strategy
                    margin = 0; // tie -> margin 0
                } else {
                    winner = sorted.get(0).getKey();
                    int second = sorted.size() > 1 ? sorted.get(1).getValue() : 0;
                    margin = topVotes - second; // diff top1–top2
                }
            }

            ConstituenceySummary.Builder b = new ConstituenceySummary.Builder()
                .constituencey(cons)
                .totals(totalVotes, totalReg)
                .turnout(turnout)
                .winner(winner)
                .margin(margin);
            byParty.forEach(b::partyVotes);
            summaries.put(cons, b.build());
        }
        audit.add("INFO Aggregation complete for " + summaries.size() + " constituencies");

    }

   
   
        
    	@Override
        public void exportSummaries(Path outCsv, boolean append) throws IOException {
            // TODO Auto-generated method stub
        	 Files.createDirectories(outCsv.getParent() == null ? Path.of(".") : outCsv.getParent());

             try (BufferedWriter bw = Files.newBufferedWriter(outCsv, StandardCharsets.UTF_8,
                     StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

            	 bw.write("\n==================== Constituency Summary Table ====================\n\n");

              
                 bw.write(String.format("%-20s %-12s %-12s %-12s %-15s %-10s\n",
                         "Constituency", "Votes", "Registered", "Turnout%", "Winner", "Margin"));

                 
                 bw.write("--------------------------------------------------------------------------\n");

                 for (ConstituenceySummary s : summaries.values()) {
                     bw.write(String.format("%-20s %-12d %-12d %-12.2f %-15s %-10d\n",
                             s.getConstituencey(),
                             s.getTotalVotes(),
                             s.getTotalRegistered(),
                             s.getTurnout() * 100,
                             s.getWinner(),
                             s.getMargin()
                     ));
                 }

                 bw.write("--------------------------------------------------------------------------\n");
                 bw.write("End of Report\n");
                 }
             

        }


    @Override
    public void exportWinners(Path outTxt, boolean append) throws IOException {
        // TODO Auto-generated method stub
        Files.createDirectories(outTxt.getParent() == null ? Path.of(".") : outTxt.getParent());

        try (BufferedWriter bw = Files.newBufferedWriter(outTxt, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {

            bw.write(String.format("%-15s %-15s %-10s\n",
                                   "Constituency", "Winner", "Margin"));
            bw.write("---------------------------------------------------\n");

            for (ConstituenceySummary s : summaries.values()) {
                bw.write(String.format("%-15s %-15s %-10d\n",
                                       s.getConstituencey(),
                                       s.getWinner(),
                                       s.getMargin()));
            }
        }
        audit.add("INFO Winners exported -> " + outTxt);

    }
    @Override
    public void exportAudit(Path outTxt, boolean append) throws IOException {
        // TODO Auto-generated method stub
        Files.createDirectories(outTxt.getParent() == null ? Path.of(".") : outTxt.getParent());
        try (BufferedWriter bw = Files.newBufferedWriter(outTxt, StandardCharsets.UTF_8,
            append ? StandardOpenOption.CREATE : StandardOpenOption.CREATE,
            append ? StandardOpenOption.APPEND : StandardOpenOption.TRUNCATE_EXISTING)) {
            for (String line: audit) bw.write(line + System.lineSeparator());
        }

    }


    public Map < String, ConstituenceySummary > getSummaries() {
        return summaries;
    }

    private static int parseInt(String s, int ln, String field) throws MalformedVoteRowException {
        try {
            return Integer.parseInt(s);
        }
        catch (NumberFormatException nfe) {
            throw new MalformedVoteRowException("Line " + ln + ": invalid " + field + " -> '" + s + "'");
        }
    }
    private static List < String > parseCsv(String line) {
        List < String > out = new ArrayList < > ();
        StringBuilder sb = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    sb.append('"');
                    i++;
                } else q = !q;
            }
            else if (c == ',' && !q) {
                out.add(sb.toString());
                sb.setLength(0);
            } else sb.append(c);
        }
        out.add(sb.toString());
        return out;
    }

    public void printConstituencySummary() {

        System.out.println("\n==================== Constituency Summary ====================\n");

  
        System.out.printf("%-20s %-12s %-12s %-12s %-15s %-10s%n",
                "Constituency", "Votes", "Registered", "Turnout%", "Winner", "Margin");

        System.out.println("--------------------------------------------------------------------------");

        
        for (ConstituenceySummary s : summaries.values()) {
            System.out.printf("%-20s %-12d %-12d %-12.2f %-15s %-10d%n",
                    s.getConstituencey(),
                    s.getTotalVotes(),
                    s.getTotalRegistered(),
                    s.getTurnout() * 100,
                    s.getWinner(),
                    s.getMargin()
            );
        }

        System.out.println("--------------------------------------------------------------------------");
        System.out.println("End of Summary\n");
    }
}