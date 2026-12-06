package pl.tradeengine.backtest.export;

import lombok.extern.slf4j.Slf4j;
import pl.tradeengine.backtest.confluence.DivergenceMssConfluence.Alert;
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
 * Pine overlay of {@code DivergenceMssBacktest}: per alert, what made it and what came of it.
 *
 * <ul>
 *   <li><b>DIV</b> under the H1 divergence bar;</li>
 *   <li>the two MSS as lines at the protected level each one broke, from where that level was set to
 *       the breaking bar — orange on M15, purple on H1;</li>
 *   <li><b>B</b> at the entry when the alert was traded, with TP/SL/BE on the exit and the usual
 *       green/red boxes; a grey <b>A</b> at the alert's close when it was not, with the reason in its
 *       tooltip (no FVG target, R:R too low, a position already open…);</li>
 *   <li>a table with the run's numbers and the legend.</li>
 * </ul>
 *
 * <p>Everything is drawn by time, so it shows on M15 and H1 alike. TradingView keeps 500 labels, lines
 * and boxes each; an alert takes up to three labels, so only the last {@value #MAX_ALERTS} are exported.
 */
@Slf4j
public class ConfluencePineExporter {

    static final int MAX_ALERTS = 160;
    private static final int VALUES_PER_LINE = 60;
    private static final int CHUNKS_PER_BLOCK = 10;
    private static final DateTimeFormatter WARSAW = DateTimeFormatter.ofPattern("dd.MM HH:mm")
            .withZone(ZoneId.of("Europe/Warsaw"));

    /** {@code signals[i]} is the plan made for {@code alerts[i]}; a trade belongs to the alert at its signal time. */
    public void export(List<Alert> allAlerts, List<SignalPlan> allSignals, List<Trade> trades, TradeStatistics stats,
                       int windowHours, String title, Path outputPath) throws IOException {
        int skip = Math.max(0, allAlerts.size() - MAX_ALERTS);
        List<Alert> alerts = allAlerts.subList(skip, allAlerts.size());
        List<SignalPlan> signals = allSignals.subList(skip, allSignals.size());

        Map<String, List<String>> columns = new LinkedHashMap<>();
        for (int i = 0; i < alerts.size(); i++) {
            Alert a = alerts.get(i);
            SignalPlan s = signals.get(i);
            Optional<Trade> trade = trades.stream().filter(t -> t.signalTime().equals(a.time())).findFirst();
            add(columns, "aT", ms(a.time()));
            add(columns, "aPx", price(s.close()));
            add(columns, "dT", ms(a.divergence().time().minus(Timeframe.H1.getDuration())));
            add(columns, "dLow", price(a.divergence().low()));
            add(columns, "mT", ms(a.lowerTf().time().minus(Timeframe.M15.getDuration())));
            add(columns, "mFrom", ms(a.lowerTf().levelTime()));
            add(columns, "mLvl", price(a.lowerTf().level()));
            add(columns, "hT", ms(a.higherTf().time().minus(Timeframe.H1.getDuration())));
            add(columns, "hFrom", ms(a.higherTf().levelTime()));
            add(columns, "hLvl", price(a.higherTf().level()));
            add(columns, "res", String.valueOf(trade.map(ConfluencePineExporter::result).orElse(-9)));
            add(columns, "eT", trade.map(t -> ms(t.entryTime())).orElse("0"));
            add(columns, "xT", trade.map(t -> ms(t.exitTime())).orElse("0"));
            add(columns, "ePx", price(trade.map(Trade::entryPrice).orElse(0.0)));
            add(columns, "xPx", price(trade.map(Trade::exitPrice).orElse(0.0)));
            add(columns, "slPx", price(trade.map(Trade::stopLoss).orElse(0.0)));
            add(columns, "tpPx", price(trade.map(Trade::takeProfit).orElse(0.0)));
            add(columns, "tip", "\"" + tooltip(a, s, trade) + "\"");
        }

        try (BufferedWriter w = Files.newBufferedWriter(outputPath)) {
            w.write("//@version=6\n");
            w.write("indicator('" + title + "', overlay=true, max_boxes_count=500, max_labels_count=500, "
                    + "max_lines_count=500)\n\n");
            w.write("showMss = input.bool(true, 'MSS lines', group='Show')\n");
            w.write("showTrades = input.bool(true, 'Trade boxes', group='Show')\n");
            w.write("showTable = input.bool(true, 'Stats table', group='Show')\n");
            w.write("divCol = input.color(#2962FF, 'Divergence', group='Colors')\n");
            w.write("m15Col = input.color(#FF9800, 'MSS M15', group='Colors')\n");
            w.write("h1Col = input.color(#9C27B0, 'MSS H1', group='Colors')\n");
            w.write("upCol = input.color(#089981, 'Win', group='Colors')\n");
            w.write("dnCol = input.color(#F23645, 'Loss', group='Colors')\n\n");

            for (String name : columns.keySet()) {
                String type = switch (name) {
                    case "aT", "dT", "mT", "mFrom", "hT", "hFrom", "res", "eT", "xT" -> "int";
                    case "tip" -> "string";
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
            w.write("if barstate.islast and not drawn and array.size(aT) > 0\n");
            w.write("    drawn := true\n");
            w.write("    for i = 0 to array.size(aT) - 1\n");
            w.write("        tt = array.get(tip, i)\n");
            w.write("        label.new(array.get(dT, i), array.get(dLow, i), 'DIV', xloc=xloc.bar_time, "
                    + "style=label.style_label_up, color=divCol, textcolor=color.white, size=size.tiny, tooltip=tt)\n");
            w.write("        if showMss\n");
            w.write("            line.new(array.get(mFrom, i), array.get(mLvl, i), array.get(mT, i), array.get(mLvl, i), "
                    + "xloc=xloc.bar_time, color=m15Col, width=1)\n");
            w.write("            line.new(array.get(hFrom, i), array.get(hLvl, i), array.get(hT, i), array.get(hLvl, i), "
                    + "xloc=xloc.bar_time, color=h1Col, width=2)\n");
            w.write("        r = array.get(res, i)\n");
            w.write("        if r == -9\n");
            w.write("            label.new(array.get(aT, i), array.get(aPx, i), 'A', xloc=xloc.bar_time, "
                    + "style=label.style_label_up, color=color.new(color.gray, 20), textcolor=color.white, "
                    + "size=size.tiny, tooltip=tt)\n");
            w.write("        else\n");
            w.write("            l = array.get(eT, i)\n");
            w.write("            x = r == 0 ? time : array.get(xT, i)\n");
            w.write("            e = array.get(ePx, i)\n");
            w.write("            label.new(l, e, 'B', xloc=xloc.bar_time, style=label.style_label_up, "
                    + "color=upCol, textcolor=color.white, size=size.tiny, tooltip=tt)\n");
            w.write("            if r != 0\n");
            w.write("                txt = r == 1 ? 'TP' : r == -1 ? 'SL' : 'BE'\n");
            w.write("                col = r == 1 ? upCol : r == -1 ? dnCol : color.orange\n");
            w.write("                label.new(x, array.get(xPx, i), txt, xloc=xloc.bar_time, "
                    + "style=label.style_label_down, color=col, textcolor=color.white, size=size.tiny, tooltip=tt)\n");
            w.write("            if showTrades\n");
            w.write("                box.new(l, array.get(tpPx, i), x, e, xloc=xloc.bar_time, "
                    + "border_color=color.new(upCol, 60), bgcolor=color.new(upCol, 88))\n");
            w.write("                box.new(l, e, x, array.get(slPx, i), xloc=xloc.bar_time, "
                    + "border_color=color.new(dnCol, 60), bgcolor=color.new(dnCol, 88))\n\n");

            String[][] rows = {
                    {"Window", "±" + windowHours + "h around the H1 divergence"},
                    {"Alerts", allAlerts.size() + (skip > 0 ? " (last " + alerts.size() + " drawn)" : "")},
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
            w.write("    table.cell(t, 0, " + r + ", 'MSS M15', text_color=m15Col, text_size=size.small, text_halign=text.align_left)\n");
            w.write("    table.cell(t, 1, " + r + ", 'MSS H1', text_color=h1Col, text_size=size.small, text_halign=text.align_right)\n");
            w.write("    table.cell(t, 0, " + (r + 1) + ", 'B traded', text_color=upCol, text_size=size.small, text_halign=text.align_left)\n");
            w.write("    table.cell(t, 1, " + (r + 1) + ", 'A not traded', text_color=color.gray, text_size=size.small, text_halign=text.align_right)\n");
            w.write("    table.cell(t, 0, " + (r + 2) + ", 'hover a label for details', text_size=size.tiny, text_halign=text.align_left)\n");
            w.write("    table.merge_cells(t, 0, " + (r + 2) + ", 1, " + (r + 2) + ")\n");
        }

        log.info("Exported {} of {} alerts to {}", alerts.size(), allAlerts.size(), outputPath);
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
                .append("\\nDIV H1 ").append(WARSAW.format(a.divergence().time()))
                .append("\\nMSS M15 ").append(WARSAW.format(a.lowerTf().time()))
                .append(String.format(Locale.ROOT, " (%.2f)", a.lowerTf().level()))
                .append("\\nMSS H1 ").append(WARSAW.format(a.higherTf().time()))
                .append(String.format(Locale.ROOT, " (%.2f)", a.higherTf().level()));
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
