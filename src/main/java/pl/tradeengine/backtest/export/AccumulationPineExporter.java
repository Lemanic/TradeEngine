package pl.tradeengine.backtest.export;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Buy;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Config;
import pl.tradeengine.backtest.accumulation.MomentumAccumulationSimulator.Cycle;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pine overlay of an accumulation run: a numbered label under every entry candle that bought (its
 * number within the cycle) and a box over every accumulation cycle, from the context close that started
 * it to the one that ended it, spanning its entry high/low.
 *
 * <p>Nothing here depends on the price scale. Buys are {@code plotshape}s below the bar and cycles
 * are a background tint, both of which TradingView pins to the chart's candles; the details of a buy
 * sit in the Data Window. Labels and boxes are placed at a price, and TradingView kept this plot-less
 * script on a scale of its own, so they drifted off the candles whenever the chart was zoomed.
 * The script walks the bars and gives each buy to the candle whose span holds its entry candle (on a
 * higher timeframe several buys can share one; the marker then shows the last number), and tints every
 * candle from the one holding a cycle's starting context close to the one holding its ending close.
 * Only the last {@value #MAX_OBJECTS} buys and cycles are exported, to keep the script small.
 *
 * <p>Only numbers are embedded; tooltips and box texts are composed in Pine when drawing. Embedded strings
 * made the {@code barstate.isfirst} blocks too long for TradingView (CE1020 „The if statement is too
 * long”), so every chunk also gets a block of its own.
 */
@Slf4j
public class AccumulationPineExporter {

    static final int MAX_OBJECTS = 500;
    private static final int VALUES_PER_LINE = 40;

    /** {@code layers} names the timeframes, e.g. {@code new Layers("H4", "H1", "M5")}. */
    public record Layers(String context, String window, String entry) {}

    public void export(List<Cycle> allCycles, Config config, Layers layers, String title, Path outputPath) throws IOException {
        export(allCycles, config, layers, title, List.of(), outputPath);
    }

    /** As above, with {@code extraRows} (label, value) appended to the stats table — e.g. scores of the run. */
    public void export(List<Cycle> allCycles, Config config, Layers layers, String title, List<String[]> extraRows,
                       Path outputPath) throws IOException {
        List<Buy> allBuys = allCycles.stream().flatMap(c -> c.buys().stream()).toList();
        List<Buy> buys = allBuys.subList(Math.max(0, allBuys.size() - MAX_OBJECTS), allBuys.size());
        List<Cycle> cycles = allCycles.subList(Math.max(0, allCycles.size() - MAX_OBJECTS), allCycles.size());

        Map<String, List<String>> columns = new LinkedHashMap<>();
        for (Buy b : buys) {
            add(columns, "bT", ms(b.barOpen()));
            add(columns, "bP", price(b.price()));
            add(columns, "bN", String.valueOf(b.number()));
            add(columns, "bC", String.valueOf(b.cycle()));
            add(columns, "bW1", wt(b.contextWt1()));
            add(columns, "bW2", wt(b.windowWt1()));
            add(columns, "bW3", wt(b.entryWt1()));
        }
        for (Cycle c : cycles) {
            add(columns, "cFrom", ms(c.start()));
            add(columns, "cTo", c.end() == null ? "0" : ms(c.end()));
            add(columns, "cNo", String.valueOf(c.number()));
        }

        try (BufferedWriter w = Files.newBufferedWriter(outputPath)) {
            w.write("//@version=6\n");
            w.write("// Wygenerowane przez backtest akumulacji — nie edytuj ręcznie.\n");
            w.write(String.format(Locale.ROOT, "// Reguły: %s wt1 < %.0f (fala w dół) → cykl; %s wt1 < %.0f → okno; "
                            + "dołek %s → zakup; kolejny ≥ %.1f%% niżej; koniec %d świece %s po dołku %s.%n",
                    layers.context(), config.contextBelow(), layers.window(), config.windowBelow(), layers.entry(),
                    config.minDropPct(), config.contextBarsAfterTrough(), layers.context(), layers.context()));
            // No scale argument: TradingView then pins the script to the symbol's own price scale. With values far
            // from the price (cycle numbers, wt1 in the Data Window) it may still open a scale of its own; the
            // fix is on the chart — merge the scales — and is described in the table's last row.
            w.write("indicator('" + title + "', overlay=true)\n\n");
            w.write("showCycles = input.bool(true, 'Cykle akumulacji', group='Widok')\n");
            w.write("buyCol = input.color(#089981, 'Zakup', group='Kolory')\n");
            w.write("cycleCol = input.color(#2962FF, 'Cykl', group='Kolory')\n\n");

            for (String name : columns.keySet()) {
                String type = switch (name) {
                    case "bT", "bN", "bC", "cFrom", "cTo", "cNo" -> "int";
                    default -> "float";
                };
                w.write("var " + name + " = array.new_" + type + "()\n");
            }
            List<String> chunks = new ArrayList<>();
            for (Map.Entry<String, List<String>> column : columns.entrySet()) {
                List<String> values = column.getValue();
                for (int i = 0; i < values.size(); i += VALUES_PER_LINE) {
                    chunks.add("array.concat(" + column.getKey() + ", array.from("
                            + String.join(",", values.subList(i, Math.min(i + VALUES_PER_LINE, values.size()))) + "))");
                }
            }
            for (String chunk : chunks) {
                w.write("if barstate.isfirst\n    " + chunk + "\n");
            }

            // Walked bar by bar; plotshape and bgcolor are pinned to the candles whatever the price scale.
            int maxNumber = buys.stream().mapToInt(Buy::number).max().orElse(1);
            w.write("\n// zakupy: świeca wykresu, która zawiera świecę wejścia; przy kilku zakupach w świecy — ostatni\n");
            w.write("var int bi = 0\n");
            w.write("while bi < array.size(bT) and array.get(bT, bi) < time\n");
            w.write("    bi += 1\n");
            w.write("int bN0 = na\nint bC0 = na\nfloat bP0 = na\nfloat bW10 = na\nfloat bW20 = na\nfloat bW30 = na\nint bK = 0\n");
            w.write("while bi < array.size(bT) and array.get(bT, bi) < time_close\n");
            w.write("    bN0 := array.get(bN, bi)\n    bC0 := array.get(bC, bi)\n    bP0 := array.get(bP, bi)\n");
            w.write("    bW10 := array.get(bW1, bi)\n    bW20 := array.get(bW2, bi)\n    bW30 := array.get(bW3, bi)\n");
            w.write("    bK += 1\n    bi += 1\n");
            for (int k = 1; k <= maxNumber; k++) {
                w.write(String.format(Locale.ROOT, "plotshape(bN0 == %d, 'Zakup nr %d', shape.labelup, location.belowbar, buyCol, "
                        + "text='%d', textcolor=color.white, size=size.tiny, display=display.pane)%n", k, k, k));
            }

            w.write("\n// cykle: tło od świecy z zamknięciem, które otworzyło cykl, do świecy z zamknięciem, które go skończyło\n");
            w.write("var int ci = 0\n");
            w.write("var bool inCycle = false\n");
            w.write("int cNow = na\n");
            w.write("while ci < array.size(cFrom)\n");
            w.write("    e = array.get(cTo, ci)\n");
            w.write("    if not inCycle and e != 0 and e - 1 < time\n");
            w.write("        ci += 1\n");
            w.write("        continue\n");
            w.write("    if not inCycle\n");
            w.write("        if array.get(cFrom, ci) - 1 < time_close\n");
            w.write("            inCycle := true\n");
            w.write("        else\n");
            w.write("            break\n");
            w.write("    cNow := array.get(cNo, ci)\n");
            w.write("    if e != 0 and e - 1 < time_close\n");
            w.write("        inCycle := false\n");
            w.write("        ci += 1\n");
            w.write("    else\n");
            w.write("        break\n");
            w.write("bgcolor(showCycles and not na(cNow) ? color.new(cycleCol, 85) : na, title='Cykl akumulacji')\n");

            w.write("\n// szczegóły w oknie danych (Data Window)\n");
            w.write("plot(cNow, 'Cykl nr', display=display.data_window)\n");
            w.write("plot(bN0, 'Zakup nr w cyklu', display=display.data_window)\n");
            w.write("plot(bK > 1 ? bK : na, 'Zakupów w tej świecy', display=display.data_window)\n");
            w.write("plot(bP0, 'Cena zakupu', display=display.data_window)\n");
            w.write(String.format(Locale.ROOT, "plot(bW10, 'wt1 %s przy zakupie', display=display.data_window)%n", layers.context()));
            w.write(String.format(Locale.ROOT, "plot(bW20, 'wt1 %s przy zakupie', display=display.data_window)%n", layers.window()));
            w.write(String.format(Locale.ROOT, "plot(bW30, 'wt1 %s przy zakupie', display=display.data_window)%n", layers.entry()));

            List<String[]> rowList = new ArrayList<>(List.of(new String[][]{
                    {"Cykle", allCycles.size() + (allCycles.size() > cycles.size() ? " (ost. " + cycles.size() + ")" : "")},
                    {"Zakupy", allBuys.size() + (allBuys.size() > buys.size() ? " (ost. " + buys.size() + ")" : "")},
                    {"Cykle bez zakupu", String.valueOf(allCycles.stream().filter(c -> c.buys().isEmpty()).count())},
            }));
            rowList.addAll(extraRows);
            String[][] rows = rowList.toArray(new String[0][]);
            w.write("\nvar table t = table.new(position.top_right, 2, " + (rows.length + 1) + ", "
                    + "bgcolor=color.new(color.gray, 85), border_width=1)\n");
            w.write("if barstate.islast\n");
            for (int i = 0; i < rows.length; i++) {
                w.write("    table.cell(t, 0, " + i + ", '" + rows[i][0] + "', text_size=size.small, text_halign=text.align_left)\n");
                w.write("    table.cell(t, 1, " + i + ", '" + rows[i][1] + "', text_size=size.small, text_halign=text.align_right)\n");
            }
            w.write("    table.cell(t, 0, " + rows.length + ", 'szczegóły: okno danych · druga skala ceny? prawy klik na nią: Połącz wszystkie skale w jedną', text_size=size.tiny, "
                    + "text_halign=text.align_left)\n");
            w.write("    table.merge_cells(t, 0, " + rows.length + ", 1, " + rows.length + ")\n");
        }
        log.info("Exported {} of {} buys and {} of {} cycles to {}", buys.size(), allBuys.size(), cycles.size(),
                allCycles.size(), outputPath);
    }

    private static String wt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    private static void add(Map<String, List<String>> columns, String name, String value) {
        columns.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }

    private static String ms(ZonedDateTime time) {
        return String.valueOf(time.toInstant().toEpochMilli());
    }

    private static String price(double p) {
        return String.format(Locale.ROOT, "%.2f", p);
    }
}
