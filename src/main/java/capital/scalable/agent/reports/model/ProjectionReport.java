package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Basis;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.HorizonValue;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Projection;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Scenario;

/**
 * Net contribution and the projection, ready to render.
 *
 * <p>The chart is drawn here, so the page is whole where script is stripped, as in Telegram's
 * viewer. The hover script only looks up the server's monthly values; it computes nothing.
 */
public record ProjectionReport(
		LocalDate date,
		LocalTime generatedAt,
		SessionMode sessionMode,
		String agentMode,
		Projection projection,
		long brokerCalls) {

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
