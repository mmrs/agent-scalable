package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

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

		// Zero is always in view: an axis starting at the smallest value makes a modest gain look
		// like a reversal. Both series share one scale — two y-axes would let them be scaled into
		// any relationship the reader cares to see.
		double low = 0;
		double high = 0;
		for (ByPeriod row : data) {
			low = Math.min(low, Math.min(row.gain().doubleValue(), row.cumulative().doubleValue()));
			high = Math.max(high,
					Math.max(row.gain().doubleValue(), row.cumulative().doubleValue()));
		}
		if (low == high) {
			high = low + 1;
		}
		double pad = (high - low) * HEADROOM;
		low -= pad;
		high += pad;

		StringBuilder out = new StringBuilder();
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

		// The last period always keeps its label; the regular one beside it is what gives way.
		// Both drawn, they overprint into an unreadable smear — which is what a day grouping did
		// at a phone's width.
		int step = Math.max(1, (int) Math.ceil((double) count / X_LABELS));
		int lastRegular = (count - 1) - (count - 1) % step;
		int dropped = lastRegular < count - 1 && count - 1 - lastRegular < (step + 1) / 2
				? lastRegular : -1;
		for (int index = 0; index < count; index++) {
			if ((index % step == 0 && index != dropped) || index == count - 1) {
				out.append("<text class=\"xlab\" x=\"").append(num(x(index, count, inner)))
						.append("\" y=\"").append(HEIGHT - BOTTOM + 22).append("\">")
						.append(data.get(index).key()).append("</text>");
			}
		}

		return "<svg viewBox=\"0 0 " + WIDTH + ' ' + HEIGHT + "\" role=\"img\" aria-label=\""
				+ "Realized profit and loss per period with the running cumulative\">" + out
				+ "</svg>";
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
