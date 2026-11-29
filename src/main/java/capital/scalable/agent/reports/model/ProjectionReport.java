package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.IsoFields;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Basis;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.HorizonValue;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Projection;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Scenario;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.service.AccountValueHistoryService.Comparison;
import capital.scalable.agent.portfolio.service.AccountValueHistoryService.Point;

/**
 * Net contribution and the projection, ready to render.
 *
 * <p>The chart is drawn here, so the page is whole where script is stripped, as in Telegram's
 * viewer. The hover script only looks up the server's monthly values; it computes nothing.
 *
 * @param history the account's value per kept day, oldest first; empty before the first one
 * @param check the reconstruction against the reports' own totals, or null with no overlap
 * @param writtenAt when the page was rendered; the age line counts from it, never from the file
 */
public record ProjectionReport(
		LocalDate date,
		LocalTime generatedAt,
		SessionMode sessionMode,
		String agentMode,
		Projection projection,
		long brokerCalls,
		List<Point> history,
		Comparison check,
		Instant writtenAt) {

	private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyy-MM");

	public String currency() {
		return this.projection.currency();
	}

	public boolean available() {
		return Objects.isNull(this.projection.unavailable());
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	/** "generated 23:15 · 3 CLI calls · 127 cash movement(s)". */
	public String dateline() {
		String when = Objects.isNull(this.generatedAt) ? ""
				: "generated %02d:%02d · ".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		String cost = this.brokerCalls <= 0 ? "" : "%d CLI calls · ".formatted(this.brokerCalls);
		return when + cost + "%d cash movement(s)".formatted(
				this.projection.contribution().allStatuses().movements()
						+ this.projection.contribution().excluded().size());
	}

	/** The P&amp;L's rule: a sign where one is known, the code where it is not. */
	public String currencySign() {
		return switch (Objects.isNull(currency()) ? "" : currency().toUpperCase(Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			case "CHF" -> "CHF";
			default -> currency();
		};
	}

	/** A scenario's column heading: where its rate came from, and the rate. */
	public record Column(String label, String cssClass) {
	}

	public List<Column> columns() {
		List<Column> columns = new ArrayList<>();
		int configured = 0;
		for (Scenario scenario : this.projection.scenarios()) {
			String rate = scenario.percent().toPlainString() + "% a year";
			columns.add(switch (scenario.basis()) {
				case MEASURED -> new Column("Measured · " + rate, "measuredline");
				case ZERO -> new Column("Zero growth", "zeroline");
				case CONFIGURED -> new Column("Configured · " + rate,
						"configline c" + (configured++ % 3));
			});
		}
		return columns;
	}

	/** One horizon across every scenario; a cell is a value or the month it ran out. */
	public record Row(int months, String month, List<HorizonValue> cells) {
	}

	public List<Row> rows() {
		List<Row> rows = new ArrayList<>();
		List<Integer> horizons = this.projection.horizons();
		for (int i = 0; i < horizons.size(); i++) {
			int index = i;
			rows.add(new Row(horizons.get(i), this.date.plusMonths(horizons.get(i)).format(MONTH),
					this.projection.scenarios().stream()
							.map(scenario -> scenario.horizons().get(index))
							.toList()));
		}
		return rows;
	}

	/** Every scenario month by month to the longest horizon, drawn on the server. */
	public String chart() {
		if (this.projection.scenarios().isEmpty()) {
			return "<p class=\"note\">Nothing to project.</p>";
		}
		List<String> keys = months();
		List<Column> columns = columns();
		List<PeriodChart.Series> series = new ArrayList<>();
		// Zero first, so the scenarios that grow are drawn over the flat line they leave behind.
		for (int pass = 0; pass < 2; pass++) {
			for (int i = 0; i < this.projection.scenarios().size(); i++) {
				Scenario scenario = this.projection.scenarios().get(i);
				if ((scenario.basis() == Basis.ZERO) == (pass == 0)) {
					series.add(new PeriodChart.Series(columns.get(i).cssClass(),
							scenario.monthly()));
				}
			}
		}
		return PeriodChart.lines(keys, series, "Projected account value per month, per scenario",
				"Nothing to project.");
	}

	/** The chart's x axis: this month, then one key per month to the longest horizon. */
	public List<String> months() {
		if (this.projection.scenarios().isEmpty()) {
			return List.of();
		}
		int points = this.projection.scenarios().get(0).monthly().size();
		List<String> keys = new ArrayList<>(points);
		for (int month = 0; month < points; month++) {
			keys.add(this.date.plusMonths(month).format(MONTH));
		}
		return keys;
	}

	/** One scenario as the hover reads it: the server's own monthly values, already rounded. */
	public record Line(String label, String cssClass, List<BigDecimal> values) {
	}

	/** What the tooltip shows. It looks values up by month; it never derives one. */
	public List<Line> lines() {
		List<Column> columns = columns();
		List<Line> lines = new ArrayList<>();
		for (int i = 0; i < this.projection.scenarios().size(); i++) {
			lines.add(new Line(columns.get(i).label(), columns.get(i).cssClass(),
					this.projection.scenarios().get(i).monthly()));
		}
		return lines;
	}

	/**
	 * One point of the account-value chart: a period's last kept day, rounded here so the page
	 * only looks values up.
	 */
	public record Level(String key, String date, BigDecimal total, BigDecimal contribution,
			BigDecimal lifetime, String source) {
	}

	/** Days whose cash history reaches them; before the first movement nothing is contributed. */
	private List<Point> charted() {
		return this.history.stream().filter(point -> Objects.nonNull(point.lifetime())).toList();
	}

	public boolean hasValueHistory() {
		return !charted().isEmpty();
	}

	/** The first charted day, and the first the broker itself stated rather than a rebuild. */
	public String valueFrom() {
		return charted().isEmpty() ? null : charted().get(0).date().toString();
	}

	public String statedFrom() {
		return charted().stream()
				.filter(point -> point.source() != Source.RECONSTRUCTED)
				.map(point -> point.date().toString())
				.findFirst()
				.orElse(null);
	}

	public boolean anyReconstructed() {
		return charted().stream().anyMatch(point -> point.source() == Source.RECONSTRUCTED);
	}

	/** Each grain's periods, oldest first, each the last kept day inside it. */
	public Map<String, List<Level>> levels() {
		Map<String, List<Level>> grains = new LinkedHashMap<>();
		for (String grain : List.of("day", "week", "month", "year")) {
			Map<String, Level> periods = new LinkedHashMap<>();
			for (Point point : charted()) {
				String key = switch (grain) {
					case "week" -> "%d-W%02d".formatted(point.date().get(IsoFields.WEEK_BASED_YEAR),
							point.date().get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
					case "month" -> point.date().format(MONTH);
					case "year" -> String.valueOf(point.date().getYear());
					default -> point.date().toString();
				};
				periods.put(key, new Level(key, point.date().toString(), cents(point.total()),
						cents(point.contribution()), cents(point.lifetime()),
						point.source().name().toLowerCase(Locale.ROOT)));
			}
			grains.put(grain, List.copyOf(periods.values()));
		}
		return grains;
	}

	/** The daily chart for a page without script; a browser redraws it per grain and range. */
	public String valueChart() {
		List<Level> days = levels().get("day");
		return PeriodChart.stacked(days.stream().map(Level::key).toList(),
				List.of(new PeriodChart.Series("totalline", days.stream().map(Level::total).toList()),
						new PeriodChart.Series("contribline",
								days.stream().map(Level::contribution).toList())),
				List.of(new PeriodChart.Series("lifetimeline",
						days.stream().map(Level::lifetime).toList())),
				"Broker total and net contribution", "Lifetime P/L",
				"Broker total, net contribution and lifetime P/L per kept day", "No day kept yet.");
	}

	private static BigDecimal cents(BigDecimal value) {
		return Objects.isNull(value) ? null : value.setScale(2, RoundingMode.HALF_UP);
	}

	public boolean hasMeasured() {
		return this.projection.scenario(Basis.MEASURED).isPresent();
	}

	/** A part of lifetime P/L: its sign always shown, since the parts are read as a sum. */
	public String signed(BigDecimal value) {
		if (Objects.isNull(value)) {
			return "—";
		}
		return (value.signum() < 0 ? "−" : "+") + money(value.abs());
	}

	public String money(BigDecimal value) {
		return Objects.isNull(value) ? "—" : String.format(Locale.ROOT, "%,.2f", value);
	}
}
