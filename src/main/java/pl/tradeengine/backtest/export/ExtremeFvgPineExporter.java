package pl.tradeengine.backtest.export;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.ExtremeFvgMssBacktest.Alert;
import pl.tradeengine.backtest.confluence.ExtremeFvgTouchTracker.Touch;
import pl.tradeengine.backtest.trade.SignalPlan;
import pl.tradeengine.backtest.trade.Trade;
import pl.tradeengine.backtest.trade.TradeStatistics;
import pl.tradeengine.domain.model.Timeframe;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Pine overlay of {@code ExtremeFvgMssBacktest}, per alert:
 *
 * <ul>
 *   <li>each extreme bearish FVG that was reached, as a box from where the zone began to the bar that
 *       reached it, labelled H1 or H4;</li>
 *   <li>the bullish M15 MSS as a line at the protected high it closed above;</li>
 *   <li><b>B</b> at the entry with TP/SL/BE on the exit and the green/red boxes, or a grey <b>A</b> at the
 *       alert's close when it was not traded — the reason is in the tooltip;</li>
 *   <li>a table with the run's numbers.</li>
 * </ul>
 *
 * <p>Drawn by time, so it shows on M15, H1 and H4. TradingView keeps 500 boxes, labels and lines each;
 * only the last {@value #MAX_ALERTS} alerts and, of their zones, the last {@value #MAX_ZONES} are drawn.
 */
@Slf4j
public class ExtremeFvgPineExporter {

    static final int MAX_ALERTS = 120;
    static final int MAX_ZONES = 250;
    private static final int VALUES_PER_LINE = 60;
    private static final int CHUNKS_PER_BLOCK = 10;
    private static final DateTimeFormatter WARSAW = DateTimeFormatter.ofPattern("dd.MM HH:mm")
            .withZone(ZoneId.of("Europe/Warsaw"));

    /** {@code signals[i]} is the plan made for {@code alerts[i]}; a trade belongs to the alert at its signal time. */
    public void export(List<Alert> allAlerts, List<SignalPlan> allSignals, List<Trade> trades, TradeStatistics stats,
                       String title, Path outputPath) throws IOException {
        int skip = Math.max(0, allAlerts.size() - MAX_ALERTS);
        List<Alert> alerts = allAlerts.subList(skip, allAlerts.size());
        List<SignalPlan> signals = allSignals.subList(skip, allSignals.size());

        // Declared even when empty: the drawing code below names every one of them.
        Map<String, List<String>> columns = new LinkedHashMap<>();
        for (String name : List.of("aT", "aPx", "mT", "mFrom", "mLvl", "res", "eT", "xT", "ePx", "xPx", "slPx", "tpPx",
                "tip", "zFrom", "zT", "zLo", "zHi", "zH4")) {
            columns.put(name, new ArrayList<>());
        }
        for (int i = 0; i < alerts.size(); i++) {
            Alert a = alerts.get(i);
            SignalPlan s = signals.get(i);
            Optional<Trade> trade = trades.stream().filter(t -> t.signalTime().equals(a.time())).findFirst();
            add(columns, "aT", ms(a.time()));
            add(columns, "aPx", price(s.close()));
            add(columns, "mT", ms(a.mss().time().minus(Timeframe.M15.getDuration())));
            add(columns, "mFrom", ms(a.mss().levelTime()));
            add(columns, "mLvl", price(a.mss().level()));
            add(columns, "res", String.valueOf(trade.map(ExtremeFvgPineExporter::result).orElse(-9)));
            add(columns, "eT", trade.map(t -> ms(t.entryTime())).orElse("0"));
            add(columns, "xT", trade.map(t -> ms(t.exitTime())).orElse("0"));
            add(columns, "ePx", price(trade.map(Trade::entryPrice).orElse(0.0)));
            add(columns, "xPx", price(trade.map(Trade::exitPrice).orElse(0.0)));
            add(columns, "slPx", price(trade.map(Trade::stopLoss).orElse(0.0)));
            add(columns, "tpPx", price(trade.map(Trade::takeProfit).orElse(0.0)));
            add(columns, "tip", "\"" + tooltip(a, s, trade) + "\"");
        }
        List<Touch> zones = alerts.stream().flatMap(a -> a.touches().stream()).toList();
        zones = zones.subList(Math.max(0, zones.size() - MAX_ZONES), zones.size());
        for (Touch z : zones) {
            add(columns, "zFrom", ms(z.start()));
            add(columns, "zT", ms(z.time().minus(z.timeframe().getDuration())));
            add(columns, "zLo", price(z.lower()));
            add(columns, "zHi", price(z.upper()));
            add(columns, "zH4", String.valueOf(z.timeframe() == Timeframe.H4));
        }

        try (BufferedWriter w = Files.newBufferedWriter(outputPath)) {
            w.write("//@version=6\n");
            w.write("indicator('" + title + "', overlay=true, max_boxes_count=500, max_labels_count=500, "
                    + "max_lines_count=500)\n\n");
            w.write("showZones = input.bool(true, 'Reached FVGs', group='Show')\n");
            w.write("showMss = input.bool(true, 'MSS lines', group='Show')\n");
            w.write("showTrades = input.bool(true, 'Trade boxes', group='Show')\n");
            w.write("showTable = input.bool(true, 'Stats table', group='Show')\n");
            w.write("h1Col = input.color(#FF9800, 'FVG H1', group='Colors')\n");
            w.write("h4Col = input.color(#9C27B0, 'FVG H4', group='Colors')\n");
            w.write("mssCol = input.color(#2962FF, 'MSS M15', group='Colors')\n");
            w.write("upCol = input.color(#089981, 'Win', group='Colors')\n");
            w.write("dnCol = input.color(#F23645, 'Loss', group='Colors')\n\n");

            for (String name : columns.keySet()) {
                String type = switch (name) {
                    case "aT", "mT", "mFrom", "res", "eT", "xT", "zFrom", "zT" -> "int";
                    case "tip" -> "string";
                    case "zH4" -> "bool";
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
            for (int i = 0; i < chunks.size(); i++) {
                if (i % CHUNKS_PER_BLOCK == 0) {
                    w.write("if barstate.isfirst\n");
                }
                w.write("    " + chunks.get(i) + "\n");
            }

            // Drawn once, on the last bar: every object is placed by its own time, not by the bar it is drawn on.
            w.write("\nvar bool drawn = false\n");
            w.write("if barstate.islast and not drawn\n");
            w.write("    drawn := true\n");
            w.write("    if showZones and array.size(zFrom) > 0\n");
            w.write("        for i = 0 to array.size(zFrom) - 1\n");
            w.write("            c = array.get(zH4, i) ? h4Col : h1Col\n");
            w.write("            box.new(array.get(zFrom, i), array.get(zHi, i), array.get(zT, i), array.get(zLo, i), "
                    + "xloc=xloc.bar_time, border_color=color.new(c, 30), bgcolor=color.new(c, 80), "
                    + "text=array.get(zH4, i) ? 'H4' : 'H1', text_color=c, text_size=size.tiny, "
                    + "text_halign=text.align_right)\n");
            w.write("    if array.size(aT) > 0\n");
            w.write("        for i = 0 to array.size(aT) - 1\n");
            w.write("            tt = array.get(tip, i)\n");
            w.write("            if showMss\n");
            w.write("                line.new(array.get(mFrom, i), array.get(mLvl, i), array.get(mT, i), array.get(mLvl, i), "
                    + "xloc=xloc.bar_time, color=mssCol, width=2)\n");
            w.write("            r = array.get(res, i)\n");
            w.write("            if r == -9\n");
            w.write("                label.new(array.get(aT, i), array.get(aPx, i), 'A', xloc=xloc.bar_time, "
                    + "style=label.style_label_up, color=color.new(color.gray, 20), textcolor=color.white, "
                    + "size=size.small, tooltip=tt)\n");
            w.write("            else\n");
            w.write("                l = array.get(eT, i)\n");
            w.write("                x = r == 0 ? time : array.get(xT, i)\n");
            w.write("                e = array.get(ePx, i)\n");
            w.write("                label.new(l, e, 'B', xloc=xloc.bar_time, style=label.style_label_up, "
                    + "color=upCol, textcolor=color.white, size=size.small, tooltip=tt)\n");
            w.write("                if r != 0\n");
            w.write("                    txt = r == 1 ? 'TP' : r == -1 ? 'SL' : 'BE'\n");
            w.write("                    col = r == 1 ? upCol : r == -1 ? dnCol : color.orange\n");
            w.write("                    label.new(x, array.get(xPx, i), txt, xloc=xloc.bar_time, "
                    + "style=label.style_label_down, color=col, textcolor=color.white, size=size.small, tooltip=tt)\n");
            w.write("                if showTrades\n");
            w.write("                    box.new(l, array.get(tpPx, i), x, e, xloc=xloc.bar_time, "
                    + "border_color=color.new(upCol, 60), bgcolor=color.new(upCol, 88))\n");
            w.write("                    box.new(l, e, x, array.get(slPx, i), xloc=xloc.bar_time, "
                    + "border_color=color.new(dnCol, 60), bgcolor=color.new(dnCol, 88))\n\n");

            long reached = allAlerts.stream().mapToLong(a -> a.touches().size()).sum();
            String[][] rows = {
                    {"Alerts", allAlerts.size() + (skip > 0 ? " (last " + alerts.size() + " drawn)" : "")},
                    {"Reached FVGs", String.valueOf(reached)},
                    {"Trades", String.valueOf(stats.trades())},
                    {"Win rate", String.format(Locale.ROOT, "%.1f%%", stats.winRatePct())},
                    {"Profit factor", String.format(Locale.ROOT, "%.2f", stats.profitFactor())},
                    {"Avg R", String.format(Locale.ROOT, "%.2f", stats.avgR())},
                    {"Net", String.format(Locale.ROOT, "%.1f%%", stats.returnPct())},
                    {"Max DD", String.format(Locale.ROOT, "%.1f%%", stats.maxDrawdownPct())},
            };
            w.write("var table t = table.new(position.top_right, 2, " + (rows.length + 3) + ", "
                    + "bgcolor=color.new(color.gray, 85), border_width=1)\n");
            w.write("if barstate.islast and showTable\n");
            for (int i = 0; i < rows.length; i++) {
                w.write("    table.cell(t, 0, " + i + ", '" + rows[i][0] + "', text_size=size.small, text_halign=text.align_left)\n");
                w.write("    table.cell(t, 1, " + i + ", '" + rows[i][1] + "', text_size=size.small, text_halign=text.align_right)\n");
            }
            int r = rows.length;
            w.write("    table.cell(t, 0, " + r + ", 'FVG H1', text_color=h1Col, text_size=size.small, text_halign=text.align_left)\n");
            w.write("    table.cell(t, 1, " + r + ", 'FVG H4', text_color=h4Col, text_size=size.small, text_halign=text.align_right)\n");
            w.write("    table.cell(t, 0, " + (r + 1) + ", 'MSS M15', text_color=mssCol, text_size=size.small, text_halign=text.align_left)\n");
            w.write("    table.cell(t, 1, " + (r + 1) + ", 'B traded / A not', text_color=upCol, text_size=size.small, text_halign=text.align_right)\n");
            w.write("    table.cell(t, 0, " + (r + 2) + ", 'hover a label for details', text_size=size.tiny, text_halign=text.align_left)\n");
            w.write("    table.merge_cells(t, 0, " + (r + 2) + ", 1, " + (r + 2) + ")\n");
        }

        log.info("Exported {} of {} alerts and {} reached zones to {}", alerts.size(), allAlerts.size(), zones.size(), outputPath);
    }

    private static int result(Trade t) {
        return switch (t.exitReason()) {
            case TP -> 1;
            case SL -> -1;
            case BE -> 2;
            case OPEN_AT_END -> 0;
        };
    }

    private static String tooltip(Alert a, SignalPlan s, Optional<Trade> trade) {
        StringBuilder sb = new StringBuilder();
        sb.append("Alert ").append(WARSAW.format(a.time()))
                .append("\\nMSS M15 ").append(WARSAW.format(a.mss().time()))
                .append(String.format(Locale.ROOT, " above %.2f", a.mss().level()))
                .append("\\nreached FVGs: ").append(a.touches().size());
        // The latest few are what the MSS answered; a long wait can collect many more.
        List<Touch> touches = a.touches();
        for (Touch z : touches.subList(Math.max(0, touches.size() - 3), touches.size())) {
            sb.append("\\n  ").append(z.timeframe()).append(' ').append(WARSAW.format(z.time()))
                    .append(String.format(Locale.ROOT, " %.2f-%.2f", z.lower(), z.upper()));
        }
        if (trade.isPresent()) {
            Trade t = trade.get();
            sb.append(String.format(Locale.ROOT, "\\nentry %.2f, SL %.2f, TP %.2f\\n%s %.2fR",
                    t.entryPrice(), t.stopLoss(), t.takeProfit(), t.exitReason(), t.rMultiple()));
        } else {
            sb.append("\\nnot traded: ").append(s.outcome());
            if (s.rewardToRisk() != null) {
                sb.append(String.format(Locale.ROOT, " (R:R %.2f)", s.rewardToRisk()));
            }
        }
        sb.append("\\ntimes: Warsaw");
        return sb.toString();
    }

    private static void add(Map<String, List<String>> columns, String name, String value) {
        columns.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
    }

    private static String price(double v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }

    private static String ms(ZonedDateTime t) {
        return String.valueOf(t.toInstant().toEpochMilli());
    }
}
