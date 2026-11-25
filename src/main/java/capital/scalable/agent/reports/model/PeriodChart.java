package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import capital.scalable.agent.reports.model.PnlReport.ByPeriod;

/**
 * The over-time chart, drawn as SVG on the server.
 *
 * <p>Drawn here because Telegram's viewer strips {@code <script>}: a chart built in JavaScript
 * renders an empty card on the phone, which is where most of these files are read.
 *
 * <p>Geometry only. Every figure is already rounded by {@link PnlReport}, so this class scales
 * and positions values it never re-rounds — the chart cannot disagree with the table beside it.
 */
final class PeriodChart {

	private static final int WIDTH = 860;

	private static final int HEIGHT = 340;

	private static final int LEFT = 74;

	private static final int RIGHT = 16;

	private static final int TOP = 16;

	private static final int BOTTOM = 44;

	/** The P/L chart: the running panel, a gap, then the per-period panel above the x labels. */
	private static final int RUNNING_TALL = 200;

	private static final int PANEL_GAP = 30;

	private static final int PERIOD_TALL = 130;

	private static final int PNL_HEIGHT = TOP + RUNNING_TALL + PANEL_GAP + PERIOD_TALL + BOTTOM;

	/** A bar takes this share of its period's slot, and never more than the cap. */
	private static final double BAR_FILL = 0.7;

	private static final double MAX_BAR = 18;

	/** Horizontal rules, counting the top and bottom edges. */
	private static final int RULES = 4;

	/** Past this many periods the markers merge into the line they sit on, so they are dropped. */
	private static final int MARKER_CEILING = 40;

	/** Roughly this many x labels, whatever the period count. */
	private static final int X_LABELS = 10;

	/** Headroom above and below, as a fraction of the span, so an extreme is not on the edge. */
	private static final double HEADROOM = 0.08;

	private PeriodChart() {
	}

	/**
	 * One grouping's chart. Rows arrive newest-first, as the tables read them; a time axis reads
	 * left to right, so they are sorted by key here rather than reversed — the keys are
	 * zero-padded and sort as text in true order within a grouping.
	 */
	static String svg(List<ByPeriod> rows) {
		if (rows.isEmpty()) {
			return "<p class=\"note\">No sales to plot.</p>";
		}
		List<ByPeriod> data = rows.stream()
				.sorted(Comparator.comparing(ByPeriod::key))
				.toList();

		int count = data.size();
		int inner = WIDTH - LEFT - RIGHT;
		int gainTop = TOP + RUNNING_TALL + PANEL_GAP;

		// Two panels on one time axis, each on its own scale. On a shared scale a year's running
		// total flattened every period's figure onto the zero line; overlaid on two y-axes the
		// pair could be scaled into any relationship, so they are stacked instead.
		double[] running = span(data.stream().map(ByPeriod::cumulative).toList());
		double[] gains = span(data.stream().map(ByPeriod::gain).toList());

		StringBuilder out = new StringBuilder();
		frame(out, running[0], running[1], TOP, RUNNING_TALL);
		double zero = frame(out, gains[0], gains[1], gainTop, PERIOD_TALL);
		panelTitle(out, "Cumulative", TOP);
		panelTitle(out, "Realized in period", gainTop);

		double bar = Math.max(1, Math.min(MAX_BAR, inner / (double) count * BAR_FILL));
		// The time axis is inset by half a bar, so the first and last bars are drawn whole.
		double inset = bar / 2;
		StringBuilder line = new StringBuilder();
		for (int index = 0; index < count; index++) {
			ByPeriod row = data.get(index);
			double xx = x(index, count, inner, inset);
			line.append(index > 0 ? " " : "").append(num(xx)).append(',')
					.append(num(y(row.cumulative().doubleValue(), running[0], running[1], TOP,
							RUNNING_TALL)));
			double tip = y(row.gain().doubleValue(), gains[0], gains[1], gainTop, PERIOD_TALL);
			out.append("<rect class=\"gainbar\" x=\"").append(num(xx - bar / 2))
					.append("\" y=\"").append(num(Math.min(tip, zero)))
					.append("\" width=\"").append(num(bar))
					.append("\" height=\"").append(num(Math.abs(zero - tip)))
					.append("\" fill=\"")
					.append(row.gain().signum() >= 0 ? "var(--up)" : "var(--down)")
					.append("\"/>");
		}
		out.append("<polyline class=\"cumline\" points=\"").append(line).append("\"/>");

		if (count <= MARKER_CEILING) {
			for (int index = 0; index < count; index++) {
				out.append("<circle class=\"dot\" cx=\"").append(num(x(index, count, inner, inset)))
						.append("\" cy=\"")
						.append(num(y(data.get(index).cumulative().doubleValue(), running[0],
								running[1], TOP, RUNNING_TALL)))
						.append("\" r=\"4\" fill=\"var(--accent)\"/>");
			}
		}

		xLabels(out, data.stream().map(ByPeriod::key).toList(), PNL_HEIGHT, inset);
		return wrap(out, PNL_HEIGHT,
				"Running cumulative realized profit and loss, and each period's own figure below it");
	}

	/**
	 * One line per series over shared period keys, on one scale. Each series names the CSS class
	 * that styles it, so a page can tell them apart by dash as well as by colour.
	 */
	record Series(String cssClass, List<BigDecimal> values) {
	}

	/**
	 * Several series over the same periods, oldest first. Rows arrive newest-first like
	 * {@link #svg}'s, and are sorted by key here for the same reason.
	 *
	 * <p>Series are drawn in order, so the last sits on top where two coincide. An axis whose
	 * values are never negative starts at zero rather than padding below it.
	 */
	static String lines(List<String> keys, List<Series> series, String label, String empty) {
		if (keys.isEmpty()) {
			return "<p class=\"note\">" + empty + "</p>";
		}
		List<Integer> order = IntStream.range(0, keys.size()).boxed()
				.sorted(Comparator.comparing(keys::get))
				.toList();
		int count = keys.size();
		int inner = WIDTH - LEFT - RIGHT;
		int tall = HEIGHT - TOP - BOTTOM;
		List<BigDecimal> all = series.stream().flatMap(each -> each.values().stream()).toList();
		double[] span = span(all);
		if (all.stream().allMatch(value -> value.signum() >= 0)) {
			span[0] = 0;
		}

		StringBuilder out = new StringBuilder();
		frame(out, span[0], span[1], TOP, tall);
		for (Series each : series) {
			StringBuilder points = new StringBuilder();
			for (int index = 0; index < count; index++) {
				points.append(index > 0 ? " " : "").append(num(x(index, count, inner))).append(',')
						.append(num(y(each.values().get(order.get(index)).doubleValue(), span[0],
								span[1], TOP, tall)));
			}
			out.append("<polyline class=\"").append(each.cssClass()).append("\" points=\"")
					.append(points).append("\"/>");
		}
		if (count <= MARKER_CEILING) {
			for (Series each : series) {
				for (int index = 0; index < count; index++) {
					out.append("<circle class=\"dot ").append(each.cssClass()).append("\" cx=\"")
							.append(num(x(index, count, inner))).append("\" cy=\"")
							.append(num(y(each.values().get(order.get(index)).doubleValue(),
									span[0], span[1], TOP, tall)))
							.append("\" r=\"4\"/>");
				}
			}
		}
		xLabels(out, order.stream().map(keys::get).toList(), HEIGHT, 0);
		return wrap(out, HEIGHT, label);
	}

	/**
	 * Two panels of lines on one time axis, each on its own scale: levels that move together on
	 * top, and below them a figure far smaller that the top scale would flatten. Keys arrive oldest
	 * first; every series holds one value per key.
	 */
	static String stacked(List<String> keys, List<Series> top, List<Series> bottom, String topTitle,
			String bottomTitle, String label, String empty) {
		if (keys.isEmpty()) {
			return "<p class=\"note\">" + empty + "</p>";
		}
		int count = keys.size();
		int inner = WIDTH - LEFT - RIGHT;
		int lowerTop = TOP + RUNNING_TALL + PANEL_GAP;
		double[] upper = fit(top.stream().flatMap(each -> each.values().stream()).toList());
		double[] lower = span(bottom.stream().flatMap(each -> each.values().stream()).toList());

		StringBuilder out = new StringBuilder();
		frame(out, upper[0], upper[1], TOP, RUNNING_TALL);
		frame(out, lower[0], lower[1], lowerTop, PERIOD_TALL);
		panelTitle(out, topTitle, TOP);
		panelTitle(out, bottomTitle, lowerTop);
		for (int panel = 0; panel < 2; panel++) {
			List<Series> series = panel == 0 ? top : bottom;
			double[] scale = panel == 0 ? upper : lower;
			int panelTop = panel == 0 ? TOP : lowerTop;
			int tall = panel == 0 ? RUNNING_TALL : PERIOD_TALL;
			for (Series each : series) {
				StringBuilder points = new StringBuilder();
				for (int index = 0; index < count; index++) {
					points.append(index > 0 ? " " : "").append(num(x(index, count, inner)))
							.append(',').append(num(y(each.values().get(index).doubleValue(),
									scale[0], scale[1], panelTop, tall)));
				}
				out.append("<polyline class=\"").append(each.cssClass()).append("\" points=\"")
						.append(points).append("\"/>");
			}
		}
		xLabels(out, keys, PNL_HEIGHT, 0);
		return wrap(out, PNL_HEIGHT, label);
	}

	/**
	 * Two panels on one time axis, as the P/L chart: the cumulative net as a line on top, and below
	 * it money in as a bar above zero, money out below it and the period's net as a line across
	 * both. Position tells In from Out without colour; a zero row draws no bar but keeps its slot.
	 */
	static String flows(List<String> keys, List<BigDecimal> in, List<BigDecimal> out,
			List<BigDecimal> net, List<BigDecimal> cumulative, String label, String empty) {
		if (keys.isEmpty()) {
			return "<p class=\"note\">" + empty + "</p>";
		}
		List<Integer> order = IntStream.range(0, keys.size()).boxed()
				.sorted(Comparator.comparing(keys::get))
				.toList();
		int count = keys.size();
		int inner = WIDTH - LEFT - RIGHT;
		int periodTop = TOP + RUNNING_TALL + PANEL_GAP;
		double[] running = span(cumulative);
		double[] span = span(Stream.of(in, out, net).flatMap(List::stream).toList());

		StringBuilder svg = new StringBuilder();
		frame(svg, running[0], running[1], TOP, RUNNING_TALL);
		double zero = frame(svg, span[0], span[1], periodTop, PERIOD_TALL);
		panelTitle(svg, "Cumulative net", TOP);
		panelTitle(svg, "In, out and net in period", periodTop);
		double bar = Math.max(1, Math.min(MAX_BAR, inner / (double) count * BAR_FILL));
		double inset = bar / 2;
		StringBuilder line = new StringBuilder();
		StringBuilder cumLine = new StringBuilder();
		for (int index = 0; index < count; index++) {
			int row = order.get(index);
			double xx = x(index, count, inner, inset);
			for (BigDecimal value : List.of(in.get(row), out.get(row))) {
				if (value.signum() == 0) {
					continue;
				}
				double tip = y(value.doubleValue(), span[0], span[1], periodTop, PERIOD_TALL);
				svg.append("<rect class=\"").append(value.signum() > 0 ? "inbar" : "outbar")
						.append("\" x=\"").append(num(xx - bar / 2))
						.append("\" y=\"").append(num(Math.min(tip, zero)))
						.append("\" width=\"").append(num(bar))
						.append("\" height=\"").append(num(Math.abs(zero - tip))).append("\"/>");
			}
			String gap = index > 0 ? " " : "";
			line.append(gap).append(num(xx)).append(',').append(num(
					y(net.get(row).doubleValue(), span[0], span[1], periodTop, PERIOD_TALL)));
			cumLine.append(gap).append(num(xx)).append(',').append(num(y(
					cumulative.get(row).doubleValue(), running[0], running[1], TOP, RUNNING_TALL)));
		}
		svg.append("<polyline class=\"netline\" points=\"").append(line).append("\"/>");
		svg.append("<polyline class=\"cumline\" points=\"").append(cumLine).append("\"/>");
		if (count <= MARKER_CEILING) {
			for (int index = 0; index < count; index++) {
				int row = order.get(index);
				String cx = num(x(index, count, inner, inset));
				svg.append("<circle class=\"dot netline\" cx=\"").append(cx).append("\" cy=\"")
						.append(num(y(net.get(row).doubleValue(), span[0], span[1], periodTop,
								PERIOD_TALL)))
						.append("\" r=\"4\"/>");
				svg.append("<circle class=\"dot cumline\" cx=\"").append(cx).append("\" cy=\"")
						.append(num(y(cumulative.get(row).doubleValue(), running[0], running[1],
								TOP, RUNNING_TALL)))
						.append("\" r=\"4\"/>");
			}
		}
		xLabels(svg, order.stream().map(keys::get).toList(), PNL_HEIGHT, inset);
		return wrap(svg, PNL_HEIGHT, label);
	}

	/**
	 * The low and high of the value axis. Zero is always in view: an axis starting at the smallest
	 * value makes a modest gain look like a reversal.
	 */
	/** As {@link #span}, without forcing zero in: for levels, which zero would flatten. */
	private static double[] fit(List<BigDecimal> values) {
		double low = values.stream().mapToDouble(BigDecimal::doubleValue).min().orElse(0);
		double high = values.stream().mapToDouble(BigDecimal::doubleValue).max().orElse(0);
		if (low == high) {
			low -= 1;
			high += 1;
		}
		double pad = (high - low) * HEADROOM;
		return new double[] {low - pad, high + pad};
	}

	private static double[] span(List<BigDecimal> values) {
		double low = 0;
		double high = 0;
		for (BigDecimal value : values) {
			low = Math.min(low, value.doubleValue());
			high = Math.max(high, value.doubleValue());
		}
		if (low == high) {
			high = low + 1;
		}
		double pad = (high - low) * HEADROOM;
		return new double[] {low - pad, high + pad};
	}

	/** Grid, value labels and the zero line; returns the zero line's y. */
	private static double frame(StringBuilder out, double low, double high, int top, int tall) {
		for (int rule = 0; rule <= RULES; rule++) {
			double value = low + (high - low) * rule / RULES;
			double yy = y(value, low, high, top, tall);
			out.append("<line class=\"grid\" x1=\"").append(LEFT).append("\" y1=\"")
					.append(num(yy)).append("\" x2=\"").append(WIDTH - RIGHT).append("\" y2=\"")
					.append(num(yy)).append("\"/>");
			out.append("<text class=\"ylab\" x=\"").append(LEFT - 9).append("\" y=\"")
					.append(num(yy + 4)).append("\">").append(axisLabel(value)).append("</text>");
		}
		double zero = y(0, low, high, top, tall);
		// A fitted panel may not reach zero; its line would land in the panel below.
		if (low <= 0 && high >= 0) {
			out.append("<line class=\"zero\" x1=\"").append(LEFT).append("\" y1=\"").append(num(zero))
					.append("\" x2=\"").append(WIDTH - RIGHT).append("\" y2=\"").append(num(zero))
					.append("\"/>");
		}
		return zero;
	}

	/**
	 * A panel's name just above its top-left corner, so two value axes are never read as one.
	 * Above rather than inside: a line running along the panel's top drew straight through it.
	 */
	private static void panelTitle(StringBuilder out, String title, int top) {
		out.append("<text class=\"ptitle\" x=\"").append(LEFT + 6).append("\" y=\"")
				.append(top - 5).append("\">").append(title).append("</text>");
	}

	/** Period labels along the bottom, keys already oldest-first. */
	private static void xLabels(StringBuilder out, List<String> keys, int height, double inset) {
		int count = keys.size();
		int inner = WIDTH - LEFT - RIGHT;
		// The last period always keeps its label; a regular one closer to it than a full step is
		// what gives way. Both drawn, they overprint into an unreadable smear — at a step of two,
		// one period apart, the half-step rule this replaced still let them.
		int step = Math.max(1, (int) Math.ceil((double) count / X_LABELS));
		int lastRegular = (count - 1) - (count - 1) % step;
		int dropped = lastRegular < count - 1 ? lastRegular : -1;
		for (int index = 0; index < count; index++) {
			if ((index % step == 0 && index != dropped) || index == count - 1) {
				// The last label ends at the plot edge; centred there, its tail runs off the chart.
				String end = index == count - 1 && count > 1 ? " style=\"text-anchor:end\"" : "";
				out.append("<text class=\"xlab\"").append(end).append(" x=\"")
						.append(num(x(index, count, inner, inset)))
						.append("\" y=\"").append(height - BOTTOM + 22).append("\">")
						.append(keys.get(index)).append("</text>");
			}
		}
	}

	private static String wrap(StringBuilder out, int height, String label) {
		return "<svg viewBox=\"0 0 " + WIDTH + ' ' + height + "\" role=\"img\" aria-label=\""
				+ label + "\">" + out + "</svg>";
	}

	private static double x(int index, int count, int inner) {
		return x(index, count, inner, 0);
	}

	/** As {@link #x(int, int, int)}, with the first and last periods moved in from each edge. */
	private static double x(int index, int count, int inner, double inset) {
		return count == 1
				? LEFT + inner / 2.0
				: LEFT + inset + (inner - 2 * inset) * ((double) index / (count - 1));
	}

	private static double y(double value, double low, double high, int top, int tall) {
		return top + tall * (1 - (value - low) / (high - low));
	}

	/** Thousands are abbreviated: a four-figure label does not fit the gutter beside the axis. */
	private static String axisLabel(double value) {
		return Math.abs(value) >= 1000
				? String.format(Locale.ROOT, "%.1fk", value / 1000)
				: String.valueOf(Math.round(value));
	}

	/** Never the platform locale: an SVG coordinate written with a decimal comma is not a number. */
	private static String num(double value) {
		return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).toPlainString();
	}
}
