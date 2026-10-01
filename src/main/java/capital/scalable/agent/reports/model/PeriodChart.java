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
		int tall = HEIGHT - TOP - BOTTOM;

		// Both series share one scale — two y-axes would let them be scaled into any relationship
		// the reader cares to see.
		double[] span = span(data.stream()
				.flatMap(row -> Stream.of(row.gain(), row.cumulative()))
				.toList());
		double low = span[0];
		double high = span[1];

		StringBuilder out = new StringBuilder();
		double zero = frame(out, low, high, tall);

		StringBuilder points = new StringBuilder();
		StringBuilder running = new StringBuilder();
		for (int index = 0; index < count; index++) {
			ByPeriod row = data.get(index);
			double xx = x(index, count, inner);
			points.append(index > 0 ? " " : "").append(num(xx)).append(',')
					.append(num(y(row.gain().doubleValue(), low, high, tall)));
			running.append(index > 0 ? " " : "").append(num(xx)).append(',')
					.append(num(y(row.cumulative().doubleValue(), low, high, tall)));
		}

		// The area takes the sign of the latest period, matching the headline above it.
		String hue = data.get(count - 1).gain().signum() >= 0 ? "var(--up)" : "var(--down)";
		out.append("<polygon class=\"gainarea\" style=\"fill:").append(hue).append("\" points=\"")
				.append(num(LEFT)).append(',').append(num(zero)).append(' ').append(points)
				.append(' ')
				.append(num(x(count - 1, count, inner))).append(',').append(num(zero))
				.append("\"/>");
		out.append("<polyline class=\"gainline\" style=\"stroke:").append(hue)
				.append("\" points=\"").append(points).append("\"/>");
		out.append("<polyline class=\"cumline\" points=\"").append(running).append("\"/>");

		if (count <= MARKER_CEILING) {
			for (int index = 0; index < count; index++) {
				ByPeriod row = data.get(index);
				double xx = x(index, count, inner);
				out.append("<circle class=\"dot\" cx=\"").append(num(xx)).append("\" cy=\"")
						.append(num(y(row.cumulative().doubleValue(), low, high, tall)))
						.append("\" r=\"4\" fill=\"var(--accent)\"/>");
				out.append("<circle class=\"dot\" cx=\"").append(num(xx)).append("\" cy=\"")
						.append(num(y(row.gain().doubleValue(), low, high, tall)))
						.append("\" r=\"4\" fill=\"")
						.append(row.gain().signum() >= 0 ? "var(--up)" : "var(--down)")
						.append("\"/>");
			}
		}

		xLabels(out, data.stream().map(ByPeriod::key).toList());
		return wrap(out, "Realized profit and loss per period with the running cumulative");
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
		frame(out, span[0], span[1], tall);
		for (Series each : series) {
			StringBuilder points = new StringBuilder();
			for (int index = 0; index < count; index++) {
				points.append(index > 0 ? " " : "").append(num(x(index, count, inner))).append(',')
						.append(num(y(each.values().get(order.get(index)).doubleValue(), span[0],
								span[1], tall)));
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
									span[0], span[1], tall)))
							.append("\" r=\"4\"/>");
				}
			}
		}
		xLabels(out, order.stream().map(keys::get).toList());
		return wrap(out, label);
	}

	/**
	 * The low and high of the value axis. Zero is always in view: an axis starting at the smallest
	 * value makes a modest gain look like a reversal.
	 */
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
	private static double frame(StringBuilder out, double low, double high, int tall) {
		for (int rule = 0; rule <= RULES; rule++) {
			double value = low + (high - low) * rule / RULES;
			double yy = y(value, low, high, tall);
			out.append("<line class=\"grid\" x1=\"").append(LEFT).append("\" y1=\"")
					.append(num(yy)).append("\" x2=\"").append(WIDTH - RIGHT).append("\" y2=\"")
					.append(num(yy)).append("\"/>");
			out.append("<text class=\"ylab\" x=\"").append(LEFT - 9).append("\" y=\"")
					.append(num(yy + 4)).append("\">").append(axisLabel(value)).append("</text>");
		}
		double zero = y(0, low, high, tall);
		out.append("<line class=\"zero\" x1=\"").append(LEFT).append("\" y1=\"").append(num(zero))
				.append("\" x2=\"").append(WIDTH - RIGHT).append("\" y2=\"").append(num(zero))
				.append("\"/>");
		return zero;
	}

	/** Period labels along the bottom, keys already oldest-first. */
	private static void xLabels(StringBuilder out, List<String> keys) {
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
						.append(num(x(index, count, inner)))
						.append("\" y=\"").append(HEIGHT - BOTTOM + 22).append("\">")
						.append(keys.get(index)).append("</text>");
			}
		}
	}

	private static String wrap(StringBuilder out, String label) {
		return "<svg viewBox=\"0 0 " + WIDTH + ' ' + HEIGHT + "\" role=\"img\" aria-label=\""
				+ label + "\">" + out + "</svg>";
	}

	private static double x(int index, int count, int inner) {
		return count == 1 ? LEFT + inner / 2.0 : LEFT + inner * ((double) index / (count - 1));
	}

	private static double y(double value, double low, double high, int tall) {
		return TOP + tall * (1 - (value - low) / (high - low));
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
