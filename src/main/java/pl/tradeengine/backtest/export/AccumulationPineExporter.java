package pl.tradeengine.backtest.export;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pine overlay of an accumulation run, optionally with its profit-taking: buys as numbered markers under
 * the candle and their cycles as a blue background; sales as numbered markers above the candle and their
 * cycles as an orange background. The sales' cycles and prices must already be real ones (see
 * {@code SignalMirror.result}).
 *
 * <p>Nothing here depends on the price scale. Markers are {@code plotshape}s below/above the bar and cycles
 * are a background tint, both of which TradingView pins to the chart's candles; the details sit in the Data
 * Window. Labels and boxes are placed at a price, and TradingView kept such a script on a scale of its own,
 * so they drifted off the candles whenever the chart was zoomed. The script walks the bars and gives each
 * signal to the candle whose span holds its entry candle (on a higher timeframe several can share one; the
 * marker then shows the last number), and tints every candle from the one holding a cycle's starting context
 * close to the one holding its ending close. Only the last {@value #MAX_OBJECTS} signals and cycles of each
 * track are exported, to keep the script small.
 *
 * <p>Only numbers are embedded, in functions (see {@code writeTrack}). Embedded strings made the {@code barstate.isfirst} blocks too long for
 * TradingView (CE1020 „The if statement is too long”), so every chunk also gets a block of its own.
 */
@Slf4j
public class AccumulationPineExporter {

    static final int MAX_OBJECTS = 500;
    private static final int VALUES_PER_LINE = 40;
    private static final int LINES_PER_FUNCTION = 5;

    /** {@code layers} names the timeframes, e.g. {@code new Layers("H4", "H1", "M5")}. */
    /** Numbered labels per side; higher numbers share one „N+” label (TradingView's 64-plot limit). */
    static final int MAX_NUMBERED = 8;

    public record Layers(String context, String window, String entry) {}

    public enum Side {
        BUY("b", "c", "Zakup", "Zakupy", "Cykle zakupu", "Cykle bez zakupu", "buyCol", "cycleCol",
                "shape.labelup", "location.belowbar", "<", "dołek", "niżej"),
        SELL("s", "d", "Sprzedaż", "Sprzedaże", "Cykle sprzedaży", "Cykle bez sprzedaży", "sellCol", "sellCycleCol",
                "shape.labeldown", "location.abovebar", ">", "szczyt", "wyżej");

        final String signalPrefix;
        final String cyclePrefix;
        final String one;
        final String many;
        final String cyclesLabel;
        final String emptyCyclesLabel;
        final String color;
        final String cycleColor;
        final String shape;
        final String location;
        final String comparison;
        final String extreme;
        final String further;

        Side(String signalPrefix, String cyclePrefix, String one, String many, String cyclesLabel, String emptyCyclesLabel,
             String color, String cycleColor, String shape, String location, String comparison, String extreme,
             String further) {
            this.signalPrefix = signalPrefix;
            this.cyclePrefix = cyclePrefix;
            this.one = one;
            this.many = many;
            this.cyclesLabel = cyclesLabel;
            this.emptyCyclesLabel = emptyCyclesLabel;
            this.color = color;
            this.cycleColor = cycleColor;
            this.shape = shape;
            this.location = location;
            this.comparison = comparison;
            this.extreme = extreme;
            this.further = further;
        }
    }

    /**
     * One set of signals to draw. {@code config} holds the thresholds as the simulator saw them — for a SELL
     * track the mirrored, negative ones; they are printed with their real sign.
     */
    public record Track(Side side, List<Cycle> cycles, Config config, Layers layers, Set<Instant> highlighted,
                        String highlightText) {
        public Track(Side side, List<Cycle> cycles, Config config, Layers layers) {
            this(side, cycles, config, layers, Set.of(), null);
        }
    }

    /**
     * Extra markers on the candles holding the given instants, e.g. the confirmations of H4 divergences. Times are
     * matched like the signals: the candle whose span holds the instant.
     */
    public record Marker(String title, List<Instant> times, String shape, String location, String color, String text) {}

    public void export(List<Cycle> allCycles, Config config, Layers layers, String title, Path outputPath) throws IOException {
        export(List.of(new Track(Side.BUY, allCycles, config, layers)), title, List.of(), outputPath);
    }

    /** As above, with {@code extraRows} (label, value) appended to the stats table — e.g. scores of the run. */
    public void export(List<Cycle> allCycles, Config config, Layers layers, String title, List<String[]> extraRows,
                       Path outputPath) throws IOException {
        export(List.of(new Track(Side.BUY, allCycles, config, layers)), title, extraRows, outputPath);
    }

    public void export(List<Track> tracks, String title, List<String[]> extraRows, Path outputPath) throws IOException {
        export(tracks, title, extraRows, List.of(), outputPath);
    }

    public void export(List<Track> tracks, String title, List<String[]> extraRows, List<Marker> markers, Path outputPath)
            throws IOException {
        try (BufferedWriter w = Files.newBufferedWriter(outputPath)) {
            w.write("//@version=6\n");
            w.write("// Wygenerowane przez backtest akumulacji — nie edytuj ręcznie.\n");
            for (Track t : tracks) {
                w.write("// " + rules(t) + "\n");
            }
            w.write("indicator('" + title + "', overlay=true)\n\n");
            w.write("showCycles = input.bool(true, 'Cykle (tło)', group='Widok')\n");
            w.write("buyCol = input.color(#089981, 'Zakup', group='Kolory')\n");
            w.write("cycleCol = input.color(#2962FF, 'Cykl zakupu', group='Kolory')\n");
            w.write("sellCol = input.color(#F23645, 'Sprzedaż', group='Kolory')\n");
            w.write("sellCycleCol = input.color(#FF9800, 'Cykl sprzedaży', group='Kolory')\n");

            List<String[]> rows = new ArrayList<>();
            for (Track t : tracks) {
                writeTrack(w, t);
                List<Buy> all = t.cycles().stream().flatMap(c -> c.buys().stream()).toList();
                int shownSignals = Math.min(all.size(), MAX_OBJECTS);
                int shownCycles = Math.min(t.cycles().size(), MAX_OBJECTS);
                rows.add(new String[]{t.side().cyclesLabel, t.cycles().size()
                        + (t.cycles().size() > shownCycles ? " (ost. " + shownCycles + ")" : "")});
                rows.add(new String[]{t.side().many, all.size() + (all.size() > shownSignals ? " (ost. " + shownSignals + ")" : "")});
                rows.add(new String[]{t.side().emptyCyclesLabel,
                        String.valueOf(t.cycles().stream().filter(c -> c.buys().isEmpty()).count())});
            }
            for (int m = 0; m < markers.size(); m++) {
                writeMarker(w, markers.get(m), "m" + m);
                rows.add(new String[]{markers.get(m).title(), String.valueOf(Math.min(markers.get(m).times().size(), MAX_OBJECTS))});
            }
            rows.addAll(extraRows);

            w.write("\nvar table t = table.new(position.top_right, 2, " + (rows.size() + 1) + ", "
                    + "bgcolor=color.new(color.gray, 85), border_width=1)\n");
            w.write("if barstate.islast\n");
            for (int i = 0; i < rows.size(); i++) {
                w.write("    table.cell(t, 0, " + i + ", '" + rows.get(i)[0] + "', text_size=size.small, text_halign=text.align_left)\n");
                w.write("    table.cell(t, 1, " + i + ", '" + rows.get(i)[1] + "', text_size=size.small, text_halign=text.align_right)\n");
            }
            w.write("    table.cell(t, 0, " + rows.size() + ", 'szczegóły: okno danych · druga skala ceny? prawy klik na nią: "
                    + "Połącz wszystkie skale w jedną', text_size=size.tiny, text_halign=text.align_left)\n");
            w.write("    table.merge_cells(t, 0, " + rows.size() + ", 1, " + rows.size() + ")\n");
        }
        log.info("Exported {} to {}", tracks.stream().map(t -> t.side() + " " + t.cycles().stream()
                .mapToInt(c -> c.buys().size()).sum()).toList(), outputPath);
    }

    /** The rules in one line, with real signs: a SELL track's mirrored thresholds are negated back. */
    public static String rules(Track t) {
        Config c = t.config();
        Layers l = t.layers();
        Side s = t.side();
        double sign = s == Side.SELL ? -1 : 1;
        return String.format(Locale.ROOT, "%s: %s wt1 %s %.0f (fala %s) → cykl; %s wt1 %s %.0f → okno; %s %s → %s; "
                        + "kolejny ≥ %.1f%% %s; koniec %d świece %s po %s %s",
                s.one, l.context(), s.comparison, sign * c.contextBelow(), s == Side.SELL ? "w górę" : "w dół",
                l.window(), s.comparison, sign * c.windowBelow(), s.extreme, l.entry(), s.one.toLowerCase(Locale.ROOT),
                c.minDropPct(), s.further, c.contextBarsAfterTrough(), l.context(), s == Side.SELL ? "szczycie" : "dołku",
                l.context());
    }

    private void writeTrack(BufferedWriter w, Track t) throws IOException {
        Side s = t.side();
        String p = s.signalPrefix;
        String q = s.cyclePrefix;
        List<Buy> all = t.cycles().stream().flatMap(c -> c.buys().stream()).toList();
        List<Buy> signals = all.subList(Math.max(0, all.size() - MAX_OBJECTS), all.size());
        List<Cycle> cycles = t.cycles().subList(Math.max(0, t.cycles().size() - MAX_OBJECTS), t.cycles().size());

        Map<String, List<String>> columns = new LinkedHashMap<>();
        for (Buy b : signals) {
            add(columns, p + "T", ms(b.barOpen()));
            add(columns, p + "P", price(b.price()));
            add(columns, p + "N", String.valueOf(b.number()));
            add(columns, p + "C", String.valueOf(b.cycle()));
            add(columns, p + "W1", wt(b.contextWt1()));
            add(columns, p + "W2", wt(b.windowWt1()));
            add(columns, p + "W3", wt(b.entryWt1()));
            if (!t.highlighted().isEmpty()) {
                add(columns, p + "X", t.highlighted().contains(b.time().toInstant()) ? "1" : "0");
            }
        }
        for (Cycle c : cycles) {
            add(columns, q + "From", ms(c.start()));
            add(columns, q + "To", c.end() == null ? "0" : ms(c.end()));
            add(columns, q + "No", String.valueOf(c.number()));
        }
        if (columns.isEmpty()) {
            return;
        }
        w.write("\n// ── " + s.many.toLowerCase(Locale.ROOT) + " ──\n");
        for (String name : columns.keySet()) {
            String type = name.endsWith("T") || name.endsWith("N") || name.endsWith("C") || name.endsWith("From")
                    || name.endsWith("To") || name.endsWith("No") || name.endsWith("X") ? "int" : "float";
            w.write("var " + name + " = array.new_" + type + "()\n");
        }
        // The data sits in functions: inlined in the main body, a few thousand values exceed its size (CE10295
        // „The main body of the script is too long”). One function per chunk of lines, one that calls them all.
        List<String> fills = new ArrayList<>();
        for (Map.Entry<String, List<String>> column : columns.entrySet()) {
            List<String> values = column.getValue();
            int chunk = VALUES_PER_LINE * LINES_PER_FUNCTION;
            for (int i = 0; i < values.size(); i += chunk) {
                String fn = "fill_" + column.getKey() + "_" + (i / chunk);
                fills.add(fn + "(" + column.getKey() + ")");
                w.write(fn + "(a) =>\n");
                for (int j = i; j < Math.min(i + chunk, values.size()); j += VALUES_PER_LINE) {
                    w.write("    array.concat(a, array.from("
                            + String.join(",", values.subList(j, Math.min(j + VALUES_PER_LINE, values.size()))) + "))\n");
                }
                w.write("    a\n");
            }
        }
        w.write("fill_" + s.signalPrefix + "() =>\n");
        for (String call : fills) {
            w.write("    " + call + "\n");
        }
        w.write("    true\n");
        w.write("if barstate.isfirst\n    fill_" + s.signalPrefix + "()\n");

        if (!signals.isEmpty()) {
            // Walked bar by bar; plotshape is pinned to the candles whatever the price scale.
            int maxNumber = signals.stream().mapToInt(Buy::number).max().orElse(1);
            w.write("var int " + p + "i = 0\n");
            w.write("while " + p + "i < array.size(" + p + "T) and array.get(" + p + "T, " + p + "i) < time\n");
            w.write("    " + p + "i += 1\n");
            w.write("int " + p + "N0 = na\nint " + p + "C0 = na\nfloat " + p + "P0 = na\nfloat " + p + "W10 = na\nfloat "
                    + p + "W20 = na\nfloat " + p + "W30 = na\nint " + p + "K = 0\n");
            if (!t.highlighted().isEmpty()) {
                w.write("int " + p + "X0 = 0\n");
            }
            w.write("while " + p + "i < array.size(" + p + "T) and array.get(" + p + "T, " + p + "i) < time_close\n");
            for (String f : List.of("N", "C", "P", "W1", "W2", "W3")) {
                w.write("    " + p + f + "0 := array.get(" + p + f + ", " + p + "i)\n");
            }
            boolean highlight = !t.highlighted().isEmpty();
            if (highlight) {
                w.write("    " + p + "X0 := math.max(" + p + "X0, array.get(" + p + "X, " + p + "i))\n");
            }
            w.write("    " + p + "K += 1\n    " + p + "i += 1\n");
            if (highlight) {
                w.write(String.format(Locale.ROOT, "plotshape(%sX0 == 1, '%s: %s', shape.diamond, %s, color.orange, text='%s', "
                        + "textcolor=color.orange, size=size.small, display=display.pane)%n", p, s.one, t.highlightText(),
                        // on the other side of the candle, so the numbered label stays readable
                        s == Side.BUY ? "location.abovebar" : "location.belowbar",
                        t.highlightText()));
                w.write("plot(" + p + "X0 == 1 ? 1 : na, '" + s.one + ": " + t.highlightText() + "', display=display.data_window)\n");
            }
            // TradingView allows 64 plots per script and a plotshape with text counts double: numbered labels only up
            // to MAX_NUMBERED, one shared label for the rest (the exact number stays in the data window)
            for (int k = 1; k <= Math.min(maxNumber, MAX_NUMBERED); k++) {
                boolean last = k == MAX_NUMBERED && maxNumber > MAX_NUMBERED;
                w.write(String.format(Locale.ROOT, "plotshape(%sN0 %s %d, '%s nr %s', %s, %s, %s, text='%s', "
                        + "textcolor=color.white, size=size.tiny, display=display.pane)%n",
                        p, last ? ">=" : "==", k, s.one, last ? k + "+" : k, s.shape, s.location, s.color, last ? k + "+" : k));
            }
            Layers l = t.layers();
            w.write("plot(" + p + "C0, '" + s.one + ": cykl nr', display=display.data_window)\n");
            w.write("plot(" + p + "N0, '" + s.one + ": nr w cyklu', display=display.data_window)\n");
            w.write("plot(" + p + "K > 1 ? " + p + "K : na, '" + s.one + ": ile w tej świecy', display=display.data_window)\n");
            w.write("plot(" + p + "P0, '" + s.one + ": cena', display=display.data_window)\n");
            w.write("plot(" + p + "W10, '" + s.one + ": wt1 " + l.context() + "', display=display.data_window)\n");
            w.write("plot(" + p + "W20, '" + s.one + ": wt1 " + l.window() + "', display=display.data_window)\n");
            w.write("plot(" + p + "W30, '" + s.one + ": wt1 " + l.entry() + "', display=display.data_window)\n");
        }

        if (!cycles.isEmpty()) {
            w.write("var int " + q + "i = 0\n");
            w.write("var bool " + q + "In = false\n");
            w.write("int " + q + "Now = na\n");
            w.write("while " + q + "i < array.size(" + q + "From)\n");
            w.write("    " + q + "e = array.get(" + q + "To, " + q + "i)\n");
            w.write("    if not " + q + "In and " + q + "e != 0 and " + q + "e - 1 < time\n");
            w.write("        " + q + "i += 1\n");
            w.write("        continue\n");
            w.write("    if not " + q + "In\n");
            w.write("        if array.get(" + q + "From, " + q + "i) - 1 < time_close\n");
            w.write("            " + q + "In := true\n");
            w.write("        else\n");
            w.write("            break\n");
            w.write("    " + q + "Now := array.get(" + q + "No, " + q + "i)\n");
            w.write("    if " + q + "e != 0 and " + q + "e - 1 < time_close\n");
            w.write("        " + q + "In := false\n");
            w.write("        " + q + "i += 1\n");
            w.write("    else\n");
            w.write("        break\n");
            w.write("bgcolor(showCycles and not na(" + q + "Now) ? color.new(" + s.cycleColor + ", 85) : na, title='"
                    + s.cyclesLabel + "')\n");
            w.write("plot(" + q + "Now, '" + s.cyclesLabel + ": nr', display=display.data_window)\n");
        }
    }

    private void writeMarker(BufferedWriter w, Marker m, String id) throws IOException {
        List<Instant> times = m.times().stream().sorted().toList();
        times = times.subList(Math.max(0, times.size() - MAX_OBJECTS), times.size());
        w.write("\n// ── " + m.title() + " ──\n");
        w.write("var " + id + "T = array.new_int()\n");
        int chunk = VALUES_PER_LINE * LINES_PER_FUNCTION;
        List<String> calls = new ArrayList<>();
        for (int i = 0; i < times.size(); i += chunk) {
            String fn = "fill_" + id + "_" + (i / chunk);
            calls.add(fn + "(" + id + "T)");
            w.write(fn + "(a) =>\n");
            for (int j = i; j < Math.min(i + chunk, times.size()); j += VALUES_PER_LINE) {
                w.write("    array.concat(a, array.from(" + String.join(",", times.subList(j, Math.min(j + VALUES_PER_LINE, times.size()))
                        .stream().map(x -> String.valueOf(x.toEpochMilli())).toList()) + "))\n");
            }
            w.write("    a\n");
        }
        w.write("fill_" + id + "() =>\n");
        for (String c : calls) {
            w.write("    " + c + "\n");
        }
        w.write("    true\n");
        w.write("if barstate.isfirst\n    fill_" + id + "()\n");
        w.write("var int " + id + "i = 0\n");
        w.write("while " + id + "i < array.size(" + id + "T) and array.get(" + id + "T, " + id + "i) < time\n");
        w.write("    " + id + "i += 1\n");
        w.write("bool " + id + "Hit = false\n");
        w.write("while " + id + "i < array.size(" + id + "T) and array.get(" + id + "T, " + id + "i) < time_close\n");
        w.write("    " + id + "Hit := true\n");
        w.write("    " + id + "i += 1\n");
        w.write(String.format(Locale.ROOT, "plotshape(%sHit, '%s', %s, %s, %s, text='%s', textcolor=%s, size=size.tiny, display=display.pane)%n",
                id, m.title(), m.shape(), m.location(), m.color(), m.text(), m.color()));
    }

    private static void add(Map<String, List<String>> columns, String name, String value) {
        columns.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }

    private static String ms(ZonedDateTime time) {
        return String.valueOf(time.toInstant().toEpochMilli());
    }

    private static String wt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static String price(double p) {
        return String.format(Locale.ROOT, "%.2f", p);
    }
}
