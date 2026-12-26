package capital.scalable.agent.reports.model;

import java.util.regex.Pattern;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.springframework.util.StringUtils;

import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.service.CashFlowService;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Breakdown;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Contribution;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Exclusion;
import capital.scalable.agent.cash.service.ProjectionCalculatorService.Projection;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.portfolio.model.ObservedRange;
import capital.scalable.agent.portfolio.model.PriceWindow;
import capital.scalable.agent.portfolio.model.WindowChange;
import capital.scalable.agent.reports.model.ReportDocument.Block;
import capital.scalable.agent.reports.model.ReportDocument.Card;
import capital.scalable.agent.reports.model.ReportDocument.Cards;
import capital.scalable.agent.reports.model.ReportDocument.Cell;
import capital.scalable.agent.reports.model.ReportDocument.Column;
import capital.scalable.agent.reports.model.ReportDocument.Cycle;
import capital.scalable.agent.reports.model.ReportDocument.Cycles;
import capital.scalable.agent.reports.model.ReportDocument.Entry;
import capital.scalable.agent.reports.model.ReportDocument.Grain;
import capital.scalable.agent.reports.model.ReportDocument.Group;
import capital.scalable.agent.reports.model.ReportDocument.Heading;
import capital.scalable.agent.reports.model.ReportDocument.Hero;
import capital.scalable.agent.reports.model.ReportDocument.Line;
import capital.scalable.agent.reports.model.ReportDocument.Link;
import capital.scalable.agent.reports.model.ReportDocument.Measure;
import capital.scalable.agent.reports.model.ReportDocument.Note;
import capital.scalable.agent.reports.model.ReportDocument.Panel;
import capital.scalable.agent.reports.model.ReportDocument.Period;
import capital.scalable.agent.reports.model.ReportDocument.Plot;
import capital.scalable.agent.reports.model.ReportDocument.Row;
import capital.scalable.agent.reports.model.ReportDocument.Series;
import capital.scalable.agent.reports.model.ReportDocument.Share;
import capital.scalable.agent.reports.model.ReportDocument.Shares;
import capital.scalable.agent.reports.model.ReportDocument.Signal;
import capital.scalable.agent.reports.model.ReportDocument.Signals;
import capital.scalable.agent.reports.model.ReportDocument.Stat;
import capital.scalable.agent.reports.model.ReportDocument.Stats;
import capital.scalable.agent.reports.model.ReportDocument.Table;

/**
 * Lays each report out as a {@link ReportDocument}: which figures, in what order, and the words that
 * keep them honest. It formats what the report already worked out and adds nothing up.
 */
public final class ReportDocuments {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd MMM", Locale.ENGLISH);

	private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEE dd MMM yyyy",
			Locale.ENGLISH);

	private static final String NONE = "—";

	private ReportDocuments() {
	}

	// Realized P&L

	public static ReportDocument pnl(PnlReport report, int pageSize) {
		String sign = report.currencySign();
		List<Block> blocks = new ArrayList<>();
		List<Line> lines = new ArrayList<>();
		if (report.hasKnownTax()) {
			lines.add(line("before withholding " + money(sign, report.grossBeforeWithholding()) + " — tax "
					+ money(sign, report.knownTax()) + " withheld across " + report.enrichedSales() + " of "
					+ report.sales().size() + " sale(s); the total above is settled cash"));
		}
		lines.add(line("Gross of order fees — fees are billed separately by the broker and are not netted "
				+ "here."));
		blocks.add(new Hero("Realized on positions you have sold", money(sign, report.total()),
				tone(report.total()), lines));
		report.currentYear().ifPresent(year -> year(blocks, report, year, sign));
		if (report.hasUnmatched()) {
			blocks.add(new Note("Transferred in, or older than the broker's history reaches. They have no cost "
					+ "basis, are excluded from the total above, and are never given an invented one.", true,
					report.unmatched().size() + " sale(s) had no matching purchase",
					report.unmatched().stream().map(sale -> sale.name() + " — " + units(sale.quantity())
							+ " units on " + DAY.format(sale.when())).toList()));
		}
		if (report.hasForeignCurrencyTrades()) {
			blocks.add(Note.warning(report.foreignCurrencyTrades() + " trade(s) are in another currency. They "
					+ "were never matched against the rest, so no realized figure here includes them."));
		}
		if (report.hasSales()) {
			realized(blocks, report, sign);
		}
		else {
			blocks.add(Note.of("No sales in the available history, so there is nothing realized to report."));
		}
		income(blocks, report);
		return new ReportDocument("Realized P&L", report.dateline(), blocks, pageSize,
				foot("Realized figures from your broker’s own trade history", report.currency()));
	}

	private static void year(List<Block> blocks, PnlReport report, PnlReport.ByYear year, String sign) {
		blocks.add(new Heading(year.year() + " so far", "what tax sees"));
		blocks.add(new Stats(List.of(
				new Stat("Winning sales", "+" + money(sign, year.grossGains()), "up", List.of()),
				new Stat("Losing sales", money(sign, year.grossLosses()), "down", List.of()),
				new Stat("Net", money(sign, year.gain()), tone(year.gain()), List.of(line("avg "
						+ money(sign, year.gain().divide(BigDecimal.valueOf(12), 2, RoundingMode.HALF_UP))
						+ " / month"))),
				new Stat("Tax withheld", year.taxKnown() ? money(sign, year.taxWithheld()) : null, null,
						year.taxKnown() ? List.of() : List.of(line("not yet known"))))));
		List<PnlReport.YearLoss> losses = report.currentYearLosses();
		if (!losses.isEmpty()) {
			blocks.add(Table.of(List.of(Column.text("Name"), Column.figure("Losing sales"),
					Column.figure("Worst single exit"), Column.figure("Total")),
					losses.stream().map(loss -> Row.of(loss.isin(), Cell.text(loss.name()),
							count(loss.sales()),
							Cell.figure(money(sign, loss.worstSale()), loss.worstSale())
									.under("on " + SHORT.format(loss.worstOn())),
							new Cell(money(sign, loss.loss()), "down", null, loss.loss(), null))).toList(),
					3, false, "").folded("Losses came from " + losses.size() + " name(s)", null, null));
		}
	}

	private static void realized(List<Block> blocks, PnlReport report, String sign) {
		blocks.add(new Series("Over time", sign,
				List.of(new Measure("Sales", true), new Measure("Realized", false),
						new Measure("Cumulative", false), new Measure("Tax withheld", false)),
				List.of(new Panel("Cumulative", false, List.of(new Plot(2, "line", "accent", "Cumulative"))),
						new Panel("Realized in period", false,
								List.of(new Plot(1, "bar", "sign", "Realized in period")))),
				grains(granularity -> report.byPeriod(granularity).stream()
						.map(row -> period(row.key(), BigDecimal.valueOf(row.sales()), row.gain(),
								row.cumulative(), row.taxKnown() ? row.taxWithheld() : null))
						.toList()),
				PnlReport.DEFAULT_GRAIN.key(), true));
		blocks.add(new Heading("Total by instrument", null));
		blocks.add(Table.of(List.of(Column.text("Instrument"), Column.figure("Sales"), Column.figure("Units"),
				Column.figure("Proceeds"), Column.figure("Cost"), Column.figure("Realized"),
				Column.figure("Tax withheld")),
				report.byInstrument().stream().map(row -> Row.of(row.isin(), Cell.text(row.name()),
						count(row.sales()), Cell.figure(units(row.quantity()), row.quantity()),
						amount(row.proceeds()), amount(row.cost()), Cell.toned(plain(row.gain()), row.gain()),
						known(row.taxKnown(), row.taxWithheld()))).toList(),
				5, true, ""));
		blocks.add(Note.of("FIFO: each sale is matched against the oldest still-open purchases; order "
				+ "fees are not included."));
	}

	private static void income(List<Block> blocks, PnlReport report) {
		blocks.add(new Heading("Income", null));
		if (!report.hasIncome()) {
			blocks.add(Note.of("No income records cached. Distributions, interest and standalone tax bookings "
					+ "appear here once the sync has seen them."));
			return;
		}
		blocks.add(Note.of(report.incomeRecords() + " record(s)" + (report.incomeFullyCovered() ? ""
				: ", " + report.enrichedIncome() + " of " + report.coverableIncome() + " carrying the gross and "
						+ "withheld figures — the two columns below total those only")
				+ ". Net is what reached the account. Tax bookings state no gross: they are the tax rather than "
				+ "something withheld from a payment."));
		if (report.hasForeignCurrencyIncome()) {
			blocks.add(Note.warning(report.foreignCurrencyIncome() + " income record(s) are in another currency "
					+ "and are left out of every total below."));
		}
		blocks.add(new Heading("By instrument", null));
		blocks.add(Table.of(incomeColumns("Instrument", true),
				report.incomeByInstrument().stream().map(row -> Row.of(row.isin(), Cell.text(row.name()),
						count(row.records()), known(row.covers(), row.gross()),
						known(row.covers(), row.withheld()), amount(row.net()))).toList(),
				4, true, "No income attributed to an instrument."));
		blocks.add(new Heading("Without an instrument", null));
		blocks.add(Table.of(incomeColumns("Kind", true),
				report.incomeWithoutInstrument().stream().map(row -> Row.of(Cell.text(words(row.kind())),
						count(row.records()), known(row.covers(), row.gross()),
						known(row.covers(), row.withheld()), amount(row.net()))).toList(),
				4, true, "No income without an instrument."));
		blocks.add(new Heading("Income by year", null));
		blocks.add(Table.of(incomeColumns("Year", false),
				report.incomeByYear().stream().map(row -> Row.of(count(row.year()),
						count(row.records()).under(row.taxBookings() > 0 ? "+" + row.taxBookings() + " tax" : null),
						known(row.covers(), row.gross()), known(row.hasWithheld(), row.withheld()),
						amount(row.net()))).toList(),
				0, true, ""));
		if (report.hasTaxBookings()) {
			blocks.add(new Heading("Standalone tax bookings", null));
			blocks.add(Table.of(List.of(Column.figure("Year"), Column.text("Kind"), Column.figure("Records"),
					Column.figure("Amount")),
					report.incomeTaxBookings().stream().map(row -> Row.of(count(row.year()),
							Cell.text(words(row.kind())), count(row.records()), amount(row.amount()))).toList(),
					0, true, ""));
		}
		blocks.add(Note.of("Withholding on income is a single figure as the broker states it — not itemised into "
				+ "capital-gains, solidarity and church tax the way a sale's is." + (report.hasTaxBookings()
						? " A tax booking's amount is signed as cash: a refund is positive above and reduces the "
								+ "withheld figures, which are signed as tax." : "")));
	}

	private static List<Column> incomeColumns(String first, boolean text) {
		return List.of(text ? Column.text(first) : Column.figure(first), Column.figure("Records"),
				Column.figure("Gross"), Column.figure("Tax withheld"), Column.figure("Net"));
	}

	// Trading volume

	public static ReportDocument volume(VolumeReport report, int pageSize) {
		String sign = report.currencySign();
		List<Block> blocks = new ArrayList<>();
		blocks.add(new Stats(report.headline().stream().map(card -> card.period()
				.map(period -> new Stat(card.label(), money(sign, period.volume()), null, List.of(
						new Line("bought " + money(sign, period.bought()), "up"),
						new Line("sold " + money(sign, period.sold()), "down"),
						line(period.trades() + " trade(s)"))))
				.orElseGet(() -> new Stat(card.label(), null, null, List.of(line("No trades"))))).toList()));
		if (report.settledOnly() > 0) {
			blocks.add(Note.warning(report.settledOnly() + " sale(s) are counted at the cash they settled for, "
					+ "because their tax detail has not arrived yet. Their value before withholding may be "
					+ "higher."));
		}
		if (report.foreignCurrencyTrades() > 0) {
			blocks.add(Note.warning(report.foreignCurrencyTrades()
					+ " trade(s) in another currency are left out, never converted."));
		}
		if (report.hasTrades()) {
			blocks.add(new Series("Over time", sign,
					List.of(new Measure("Volume", false), new Measure("Bought", false),
							new Measure("Sold", false), new Measure("Trades", true)),
					// Volume last, so it is on top where a period with no sales makes it equal bought.
					List.of(new Panel(null, false, List.of(new Plot(2, "dash", "down", "Sold"),
							new Plot(1, "line", "up", "Bought"), new Plot(0, "line", "accent", "Volume")))),
					grains(granularity -> report.byPeriod(granularity).stream()
							.map(row -> period(row.key(), row.volume(), row.bought(), row.sold(),
									BigDecimal.valueOf(row.trades())))
							.toList()),
					VolumeReport.DEFAULT_GRAIN.key(), true));
		}
		else {
			blocks.add(Note.of("No trades in the available history, so there is nothing to count."));
		}
		blocks.add(Note.of("Volume is bought plus sold. A sale counts at its value before the tax withheld on "
				+ "it. Order fees are billed separately by the broker and are not counted. Savings-plan purchases "
				+ "are included."));
		return new ReportDocument("Trading volume", report.dateline(), blocks, pageSize,
				foot("Volume from your broker’s own trade history", report.currency()));
	}

	// Cash flow

	public static ReportDocument cashFlow(CashFlowReport report, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		blocks.add(new Stats(report.headline().stream().map(card -> card.period()
				.map(period -> new Stat(card.label(), report.money(period.net()), null, List.of(
						new Line("in " + report.money(period.in()), "up"),
						new Line("out " + report.money(period.out()), "down"),
						line(period.movements() + " movement(s)"))))
				.orElseGet(() -> new Stat(card.label(), null, null, List.of(line("No movements"))))).toList()));
		if (report.hasMovements() && !report.basesAgree()) {
			blocks.add(Note.warning("Some movements are confirmed but not yet settled. Figures are on the "
					+ "settled basis; a period holding one shows an “all statuses” line beneath it with them "
					+ "included."));
		}
		if (report.foreignCurrency() > 0) {
			blocks.add(Note.warning(report.foreignCurrency()
					+ " movement(s) in another currency are left out, never converted."));
		}
		if (report.hasMovements()) {
			blocks.add(new Series("Over time", report.currencySign(),
					List.of(new Measure("In", false), new Measure("Out", false), new Measure("Net", false),
							new Measure("Cumulative", false), new Measure("Movements", true)),
					List.of(new Panel("Cumulative net", false,
							List.of(new Plot(3, "line", "violet", "Cumulative net"))),
							new Panel("In, out and net in period", false, List.of(new Plot(0, "bar", "up", "In"),
									new Plot(1, "bar", "down", "Out"), new Plot(2, "line", "accent", "Net")))),
					grains(granularity -> report.byPeriod(granularity).stream()
							.map(ReportDocuments::cashPeriod).toList()),
					CashFlowReport.DEFAULT_GRAIN.key(), true));
			blocks.add(new Heading("Movements", null));
			blocks.add(Table.of(List.of(Column.text("Date"), Column.text("Kind"), Column.text("Description"),
					Column.figure("Amount"), Column.text("Status")),
					report.movements().stream().map(move -> Row.of(
							Cell.text(move.at().toLocalDate().toString()), Cell.text(report.kindLabel(move)),
							Cell.text(Objects.toString(move.description(), NONE)),
							Cell.toned(report.money(move.amount()), move.amount()),
							Cell.text(words(String.valueOf(move.status()))))).toList(),
					0, true, ""));
		}
		else {
			blocks.add(Note.of("No cash movements are stored. Run portfolio_backfill_cash to fetch the "
					+ "history."));
		}
		blocks.add(Note.of("Cash in is deposits and transfers in; cash out is withdrawals and transfers out, "
				+ "each as the broker labelled it. Net is in plus out. Dividends and interest are income and are "
				+ "not counted here."
				+ (report.hasMovements() && report.basesAgree() ? " Every movement has settled, so the settled "
						+ "and all-status figures agree." : "")
				+ report.historyStart().map(from -> " History begins " + DAY.format(from) + ".").orElse("")));
		if (report.projectionNet().isPresent() && !report.excluded().isEmpty()) {
			blocks.add(Note.of("The projection’s net contribution is " + report.money(report.projectionNet().get())
					+ ", " + report.money(report.excludedNet().get().abs())
					+ (report.excludedNet().get().signum() < 0 ? " more" : " less") + " than Overall: it leaves out "
					+ report.excluded().size() + " movement(s) the broker books as deposits or withdrawals that "
					+ "are not new money."));
			blocks.add(exclusions(report.excluded()));
		}
		return new ReportDocument("Cash flow", report.dateline(), blocks, pageSize,
				foot("Cash flow from your broker’s own transaction history", report.currency()));
	}

	private static Period cashPeriod(CashFlowReport.ByPeriod row) {
		return new Period(row.key(), null,
				List.of(row.in(), row.out(), row.net(), row.cumulative(), BigDecimal.valueOf(row.movements())),
				row.basesAgree() ? null : List.of(row.inAll(), row.outAll(), row.netAll(), row.cumulativeAll(),
						BigDecimal.valueOf(row.movementsAll())),
				false);
	}

	private static Table exclusions(List<Exclusion> excluded) {
		return Table.of(List.of(Column.text("Date"), Column.text("Kind"), Column.figure("Amount"),
				Column.text("Description"), Column.text("Rule")),
				excluded.stream().map(one -> Row.of(Cell.text(one.date().toString()), Cell.text(words(one.kind())),
						amount(one.amount()), Cell.text(one.description()), Cell.text(one.pattern()))).toList(),
				0, false, "").folded(excluded.size() + " movement(s) not counted", null, null);
	}

	// Projection

	public static ReportDocument projection(ProjectionReport report, int pageSize) {
		Projection projection = report.projection();
		Contribution contribution = projection.contribution();
		String sign = report.currencySign();
		List<Block> blocks = new ArrayList<>();
		if (!report.available()) {
			blocks.add(Note.warning(projection.unavailable()));
		}
		blocks.add(new Stats(List.of(contributed(contribution, sign),
				Objects.isNull(projection.total())
						? new Stat("Broker total", null, null, List.of(line("Not supplied by the broker")))
						: new Stat("Broker total", money(sign, projection.total()), null,
								Objects.isNull(projection.cash()) ? List.of()
										: List.of(line("of which cash " + money(sign, projection.cash())))),
				Objects.isNull(projection.lifetime())
						? new Stat("Lifetime P/L", null, null, List.of(line("Not stated")))
						: new Stat("Lifetime P/L", signed(sign, projection.lifetime()), tone(projection.lifetime()),
								List.of(line("broker total less net contribution"))),
				projection.rate().determined()
						? new Stat("Money-weighted return", projection.rate().percent() + "%",
								projection.rate().annual() >= 0 ? "up" : "down",
								List.of(line("a year, over the whole cash history")))
						: new Stat("Money-weighted return", null, null,
								List.of(line(projection.rate().reason()))))));
		if (Objects.nonNull(projection.breakdown())) {
			breakdown(blocks, projection.breakdown(), projection.lifetime(), sign);
		}
		if (report.hasValueHistory()) {
			history(blocks, report, sign);
		}
		if (!projection.notices().isEmpty()) {
			blocks.add(new Note("", false, null, projection.notices()));
		}
		if (!projection.scenarios().isEmpty()) {
			scenarios(blocks, report, sign);
		}
		blocks.add(new Heading("Not counted as contribution", null));
		blocks.add(contribution.excluded().isEmpty()
				? Note.of("Every deposit and withdrawal held is counted.") : exclusions(contribution.excluded()));
		return new ReportDocument("Projection", report.dateline(), blocks, pageSize,
				foot("From your broker’s cash history and its own total", report.currency()));
	}

	private static Stat contributed(Contribution contribution, String sign) {
		CashFlowService.Totals settled = contribution.settled();
		List<Line> lines = new ArrayList<>(List.of(line("in " + money(sign, settled.in())),
				line("out " + money(sign, settled.out().negate()))));
		if (!contribution.basesAgree()) {
			lines.add(line("all statuses " + money(sign, contribution.allStatuses().net())));
		}
		return new Stat("Net contribution", money(sign, settled.net()), null, lines);
	}

	private static void breakdown(List<Block> blocks, Breakdown parts, BigDecimal lifetime, String sign) {
		blocks.add(new Heading("Where lifetime P/L comes from", null));
		if (Objects.nonNull(parts.unavailable())) {
			blocks.add(Note.of(parts.unavailable()));
			return;
		}
		List<Row> rows = new ArrayList<>(List.of(
				part("Realized", "sales matched FIFO, after withheld tax (the P&L report's total)",
						parts.realized(), sign),
				part("Unrealized", "the open positions, at the broker's prices", parts.unrealized(), sign),
				part("Income", "dividends and interest received", parts.income(), sign),
				part("Tax bookings", "outside any sale", parts.taxBookings(), sign),
				part("Other", "order fees, unpriced holdings, anything the parts above do not name",
						parts.other(), sign)));
		rows.add(new Row(List.of(Cell.text("Lifetime P/L"),
				new Cell(signed(sign, lifetime), null, null, lifetime, null)), null, true));
		blocks.add(Table.of(List.of(Column.text("Part"), Column.figure("Amount")), rows, -1, false, ""));
	}

	private static Row part(String name, String about, BigDecimal value, String sign) {
		String tone = value.signum() > 0 ? "up" : value.signum() < 0 ? "down" : null;
		return Row.of(Cell.text(name).under(about), new Cell(signed(sign, value), tone, null, value, null));
	}

	private static void history(List<Block> blocks, ProjectionReport report, String sign) {
		List<Grain> grains = Stream.of(Granularity.values()).map(granularity -> new Grain(granularity.key(),
				granularity.label(), granularity.heading(),
				report.levels().get(granularity.key()).stream().map(level -> new Period(level.key(), level.date(),
						List.of(level.total(), level.contribution(), level.lifetime()), null,
						"reconstructed".equals(level.source()))).toList())).toList();
		blocks.add(new Series("Lifetime P/L over time", sign,
				List.of(new Measure("Broker total", false), new Measure("Net contribution", false),
						new Measure("Lifetime P/L", false)),
				List.of(new Panel("Broker total and net contribution", true,
						List.of(new Plot(0, "line", "accent", "Broker total"),
								new Plot(1, "dash", "violet", "Net contribution"))),
						new Panel("Lifetime P/L", false, List.of(new Plot(2, "line", "up", "Lifetime P/L")))),
				grains, Granularity.DAY.key(), false));
		StringBuilder text = new StringBuilder("Each point is a day's last value: the last total the monitor "
				+ "read that day, or an archived report's");
		if (Objects.nonNull(report.statedFrom())) {
			text.append(" (stated by the broker from ").append(report.statedFrom()).append(')');
		}
		text.append('.');
		if (report.anyReconstructed()) {
			text.append(" Days before that are rebuilt from the trade history at stored closing prices, with cash "
					+ "walked back from the broker's own; order fees are not stored, so they are not in it.");
		}
		text.append(" Net contribution is recomputed per day from the cash history, so lifetime P/L is that day's "
				+ "total less what had been paid in by then.");
		if (Objects.nonNull(report.check())) {
			text.append(" Where a report and a rebuild cover the same day (").append(report.check().days())
					.append(" days), the rebuild is off by ").append(money(sign, report.check().meanAbsGap()))
					.append(" on average, ").append(money(sign, report.check().maxAbsGap())).append(" at most")
					.append(Objects.isNull(report.check().worstDay()) ? "." : " (" + report.check().worstDay() + ").");
		}
		blocks.add(Note.of(text.toString()));
	}

	private static void scenarios(List<Block> blocks, ProjectionReport report, String sign) {
		List<ProjectionReport.Line> lines = report.lines();
		List<String> months = report.months();
		List<Plot> plots = new ArrayList<>();
		List<String> colours = List.of("violet", "teal", "amber");
		int configured = 0;
		for (int at = 0; at < lines.size(); at++) {
			ProjectionReport.Line each = lines.get(at);
			switch (report.projection().scenarios().get(at).basis()) {
				case MEASURED -> plots.add(new Plot(at, "line", "accent", each.label()));
				// Zero first, so the scenarios that grow are drawn over the flat line they leave behind.
				case ZERO -> plots.addFirst(new Plot(at, "dash", "muted", each.label()));
				case CONFIGURED -> plots.add(new Plot(at, "line", colours.get(configured++ % 3), each.label()));
			}
		}
		blocks.add(new Series("Where the total goes", sign,
				lines.stream().map(each -> new Measure(each.label(), false)).toList(),
				List.of(new Panel(null, false, plots)),
				List.of(new Grain(Granularity.MONTH.key(), Granularity.MONTH.label(), Granularity.MONTH.heading(),
						IntStream.range(0, months.size()).mapToObj(month -> new Period(months.get(month), null,
								lines.stream().map(each -> each.values().get(month)).toList(), null, false)).toList())),
				Granularity.MONTH.key(), false));
		List<Column> columns = new ArrayList<>(List.of(Column.text("Horizon")));
		report.columns().forEach(column -> columns.add(Column.figure(column.label())));
		blocks.add(Table.of(columns, report.rows().stream().map(row -> {
			List<Cell> cells = new ArrayList<>(List.of(Cell.text(row.months() + " mo").under(row.month())));
			row.cells().forEach(cell -> cells.add(Objects.isNull(cell.value())
					? new Cell("runs out in month " + cell.depletedInMonth(), "down", null, null, null)
					: amount(cell.value())));
			return new Row(cells, null, false);
		}).toList(), -1, false, ""));
	}

	// Earnings reaction

	public static ReportDocument earningsReaction(EarningsReactionReport report, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		if (report.isEmpty()) {
			blocks.add(Note.of("No report has passed yet within the stored calendar, so there is nothing to "
					+ "measure."));
		}
		else {
			blocks.add(new Heading("Active", null));
			blocks.add(Note.of("Reports whose " + report.activeUntil() + "-day window has not closed yet, newest "
					+ "first. A window not yet reached says so."));
			blocks.add(reactions(report, report.activeWindows(), report.active(), true,
					"No report is inside its window right now."));
			blocks.add(new Heading("History", null));
			blocks.add(Note.of("Reports past their " + report.activeUntil() + "-day window, by instrument. Longer "
					+ "columns keep filling in here. Each row stands on its own."));
			if (report.history().isEmpty()) {
				blocks.add(Note.of("No report has completed its last window yet."));
			}
			report.history().forEach(group -> blocks.add(
					reactions(report, report.windows(), group.events(), false, "").folded(group.name(), group.isin(),
							group.symbol() + " · " + group.tag().label() + " · " + report.next(group.nextReport()))));
		}
		EarningsReactionReport.Coverage coverage = report.coverage();
		blocks.add(new Heading("Coverage", null));
		blocks.add(Table.of(List.of(Column.text("What"), Column.figure("Count")), List.of(
				covered("Set aside", "entries superseded by another date for the same report", coverage.setAside()),
				covered("No actual EPS", "measured reports whose actual the calendar does not hold, so the date "
						+ "itself is unconfirmed", coverage.withoutActual()),
				covered("Timing unknown", "reports, measured as after the close", coverage.unknownTiming()),
				covered("EPS not comparable", "reports with an estimate or actual more than the configured ratio "
						+ "above the largest actual of its earlier quarters", coverage.epsNotComparable()),
				covered("EPS not checked", "reports with too few earlier quarters held to check against",
						coverage.epsNotChecked()),
				covered("Unavailable", "windows missing a bar at the base or the end", coverage.unavailable()),
				covered("Suppressed", "windows crossing a suspected split", coverage.suppressed())), -1, false, ""));
		blocks.add(Note.of("The price change after each report, counted in trading days from the close of the "
				+ "last trading day before the reporting date. Raw changes in the instrument's own price — no "
				+ "adjustment for the market or for currency."
				+ (report.longestWindow() > 60 ? " The " + report.longestWindow() + "-day column is longer than a "
						+ "quarter, so it can span the next report as well." : "")
				+ " " + report.tagsLine()
				+ (Objects.isNull(report.recordStart()) ? "" : " The earnings record begins on "
						+ report.day(report.recordStart()) + "; nothing before it is held.")));
		return new ReportDocument("Earnings reaction", report.dateline(), blocks, pageSize,
				"Mechanical measurements, not investment advice. Every figure here came from the agent’s own store.");
	}

	private static Row covered(String name, String about, int count) {
		return Row.of(Cell.text(name).under(about), count(count));
	}

	private static Table reactions(EarningsReactionReport report, List<Integer> windows,
			List<EarningsReactionReport.Event> events, boolean named, String empty) {
		List<Column> columns = new ArrayList<>();
		if (named) {
			columns.add(Column.text("Instrument"));
		}
		columns.addAll(List.of(Column.text("Reported"), Column.figure("EPS est."), Column.figure("EPS actual")));
		windows.forEach(days -> columns.add(Column.figure(days == 1 ? "1 day" : days + " days")));
		return Table.of(columns, events.stream().map(event -> {
			List<Cell> cells = new ArrayList<>();
			if (named) {
				cells.add(Cell.text(event.name()).under(event.symbol() + " · " + event.tag().label() + " · "
						+ report.next(event.nextReport())));
			}
			cells.add(new Cell(report.day(event.reportedOn()), null, event.timeLabel()
					+ (event.spansSessions() > 1 ? " · 1 day spans " + event.spansSessions() + " sessions" : ""),
					BigDecimal.valueOf(event.reportedOn().toEpochDay()), null));
			cells.add(Cell.figure(event.eps(event.epsEstimate()), event.epsEstimate()));
			cells.add(Cell.figure(event.eps(event.epsActual()), event.epsActual())
					.under(Objects.isNull(event.epsActual()) ? "not published · date unconfirmed"
							: event.epsComparable() ? null : "not comparable"));
			windows.forEach(days -> cells.add(window(report, event.window(days))));
			return new Row(cells, named ? event.isin() : null, false);
		}).toList(), named ? 1 : 0, true, empty);
	}

	private static Cell window(EarningsReactionReport report, EarningsReactionReport.Window window) {
		if (Objects.isNull(window)) {
			return Cell.text(NONE);
		}
		String tone = switch (window.tone()) {
			case "pos" -> "up";
			case "neg" -> "down";
			case "muted" -> "muted";
			default -> null;
		};
		return new Cell(window.display(), tone, null, window.percent(),
				Objects.isNull(window.endsOn()) ? null : "to the close of " + report.day(window.endsOn()));
	}

	// Alert journal

	public static ReportDocument alerts(AlertJournalReport report, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		if (report.isEmpty()) {
			blocks.add(Note.of("No alert is stored for this day. A silent cycle writes nothing at all, so either "
					+ "every reading stayed inside its band or no cycle ran."));
		}
		else {
			blocks.add(new Cycles(report.sections().stream().map(section -> new Cycle(section.time(),
					section.sessionMode() + " · " + section.fired() + (section.fired() == 1 ? " alert" : " alerts")
							+ (StringUtils.hasText(section.gapNote()) ? " · " + section.gapNote() : ""),
					section.entries().stream().map(entry -> new Entry(entry.kind(), switch (entry.tone()) {
						case "sell" -> "down";
						case "buy" -> "up";
						default -> "muted";
					}, entry.name(), entry.headline())).toList())).toList()));
		}
		return new ReportDocument("Alert journal", WEEKDAY.format(report.date()) + (report.isEmpty() ? ""
				: " · " + report.fired() + " alert(s) over " + report.sections().size() + " cycle(s)"),
				blocks, pageSize, "Mechanical threshold rules, not investment advice. Every figure here came from the "
						+ "agent’s own tools.");
	}

	// Market brief

	public static ReportDocument market(MarketReport report, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		if (StringUtils.hasText(report.asOfNote())) {
			blocks.add(Note.warning(report.asOfNote()));
		}
		if (report.isEmpty()) {
			blocks.add(Note.of("No research was supplied, so this brief has nothing to report. That is an absence "
					+ "of research, not an absence of market activity."));
		}
		levels(blocks, "Indices", report.indices());
		levels(blocks, "Core stocks", report.megaCaps());
		stories(blocks, "What's moving markets", report.movingMarkets());
		stories(blocks, "Watchlist news", report.watchlistNews());
		if (report.hasSentiment()) {
			blocks.add(new Heading("Sentiment", null));
			blocks.add(new Cards(List.of(new Card(null, null, null, null, null, report.sentiment(), List.of()))));
		}
		if (report.hasEarningsCalendar()) {
			upcoming(blocks, report.upcomingEarnings(), report.earningsDays(), report.isQuietEarnings(),
					report.earningsCaveat());
		}
		return new ReportDocument("Market brief · " + DAY.format(report.date()), report.dateline(), blocks,
				pageSize, "Market context, not a recommendation.");
	}

	private static final String UNIT = "(%|percent|percentage points|points|pts|basis points|bps|bp|pp)";

	/** "off its lows" is a rise from them, not a fall. */
	private static final String OFF = "off\\b(?!\\s+(?!(at|to|near)\\b)([\\w'’-]+\\s+){0,3}lows?\\b)";

	private static final String FALL = "(down|fell|lower|declin\\w*|drop\\w*|loss)";

	/** A fall in words or by sign, before the figure, after it, or after the level it moved from. */
	private static final Pattern FELL = Pattern.compile("[~≈\\s]*([-−▼↓]|" + FALL + "|" + OFF
			+ "|[\\d.,]+\\s*" + UNIT + "?\\s*(" + FALL + "\\b|" + OFF + ")"
			+ "|[\\d.,]+\\s*(points|pts)?,?(\\s*\\(\\s*|\\s+)([-−]|[▼↓]\\s*)\\d).*", Pattern.CASE_INSENSITIVE);

	private static final Pattern ROSE = Pattern.compile("[~≈\\s]*([+▲↑]|(?!0[.,]?0*\\s*" + UNIT
			+ "?$)\\d|up|rose|higher).*", Pattern.CASE_INSENSITIVE);

	/** Which way a researched move reads, or null when its words do not say. */
	static String toneOf(String change) {
		return Objects.isNull(change) ? null : FELL.matcher(change).matches() ? "down"
				: ROSE.matcher(change).matches() ? "up" : null;
	}

	private static void levels(List<Block> blocks, String title, List<MarketReport.IndexLevel> levels) {
		if (levels.isEmpty()) {
			return;
		}
		blocks.add(new Heading(title, null));
		blocks.add(new Cards(levels.stream().map(level -> new Card(null, level.name(), level.level(),
				level.changePercent(), toneOf(level.changePercent()),
				level.note(), List.of())).toList()));
	}

	private static void stories(List<Block> blocks, String title, List<MarketReport.StoryCard> stories) {
		if (stories.isEmpty()) {
			return;
		}
		blocks.add(new Heading(title, null));
		blocks.add(new Cards(stories.stream().map(story -> new Card(null, story.headline(), null, null, null,
				story.summary(), List.of(new Link(Objects.toString(story.source(), "Source"), story.url(),
						sentiment(NewsSentiment.of(story.sentiment()))))))
				.toList()));
	}

	private static ReportDocument.Sentiment sentiment(NewsSentiment of) {
		return Objects.isNull(of) ? null : new ReportDocument.Sentiment(of.label(), of.tone());
	}

	private static void upcoming(List<Block> blocks, List<UpcomingEarnings> rows, Integer days, boolean quiet,
			String caveat) {
		if (rows.isEmpty() && !quiet && Objects.isNull(caveat)) {
			return;
		}
		blocks.add(new Heading("Upcoming earnings", null));
		if (!rows.isEmpty()) {
			blocks.add(Table.of(List.of(Column.text("Name"), Column.figure("Date")),
					rows.stream().map(row -> Row.of(row.isin(),
							Cell.text(row.name()).under(row.watched() ? "watched" : null),
							Cell.figure(WEEKDAY.format(row.date()), BigDecimal.valueOf(row.date().toEpochDay()))
									.under(StringUtils.hasText(row.timeLabel()) ? row.timeLabel() : null))).toList(),
					-1, false, ""));
			if (Objects.nonNull(days)) {
				blocks.add(Note.of("Held and watched names reporting in the next " + days + " days, from the stored "
						+ "earnings calendar."));
			}
		}
		if (quiet) {
			blocks.add(Note.of("No held or watched name reports in the next " + days + " days, per the stored "
					+ "earnings calendar."));
		}
		if (Objects.nonNull(caveat)) {
			blocks.add(Note.warning(caveat));
		}
	}

	// Portfolio overview

	public static ReportDocument portfolio(PortfolioReport report, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		blocks.add(new Hero("Total value", report.money(report.totalValue()), null, List.of(
				report.hasDayChange()
						? new Line("Day change " + (report.dayChangeAbsolute().signum() >= 0 ? "▲ " : "▼ ")
								+ (Objects.isNull(report.dayChangePercent()) ? ""
										: plain(report.dayChangePercent()) + "% · ")
								+ report.money(report.dayChangeAbsolute()), tone(report.dayChangeAbsolute()))
						: line("Day change — : the broker reported no previous close, so today's move cannot be "
								+ "computed."))));
		List<Stat> stats = new ArrayList<>();
		if (Objects.nonNull(report.unrealisedAbsolute())) {
			stats.add(new Stat("Unrealized", report.money(report.unrealisedAbsolute()),
					tone(report.unrealisedAbsolute()), List.of()));
		}
		if (Objects.nonNull(report.cash())) {
			stats.add(new Stat("Cash", report.money(report.cash()), null, List.of()));
		}
		stats.add(new Stat("Positions", String.valueOf(report.holdings().size()), null, List.of()));
		blocks.add(new Stats(stats));
		if (report.hasActionable()) {
			blocks.add(new Heading("What to look at", report.actionableSells().size() + " sell · "
					+ report.actionableBuys().size() + " buy"));
			blocks.add(new Signals(Stream.of(
					new Group("SELL", "past the sell line", signals(report, report.actionableSells())),
					new Group("BUY", "past the buy line", signals(report, report.actionableBuys())))
					.filter(group -> !group.signals().isEmpty()).toList()));
		}
		if (report.hasShocks()) {
			blocks.add(Note.warning("Gapped overnight: " + String.join(", ", report.shocked())
					+ ". Measured against the last observed close, not the exchange's print."));
		}
		if (!report.allocation().isEmpty()) {
			blocks.add(new Heading("Allocation", "by market value"));
			blocks.add(new Shares(report.allocation().stream()
					.map(slice -> new Share(slice.name(), report.money(slice.value()), slice.share())).toList()));
		}
		holdings(blocks, report);
		watchlist(blocks, report);
		if (report.hasIssues()) {
			blocks.add(new Heading("Not evaluated", null));
			blocks.add(new Note("", true, null, report.issues()));
		}
		upcoming(blocks, report.calendar(), report.calendarDays(), report.isQuietWindow(),
				report.calendarCaveat());
		return new ReportDocument("Portfolio overview", report.dateline(), blocks,
				pageSize, "Monitors and suggests, never trades.");
	}

	private static List<Signal> signals(PortfolioReport report, List<Verdict> verdicts) {
		return verdicts.stream().map(verdict -> new Signal(verdict.isin(), verdict.name(),
				report.price(verdict.averageCost()) + " → " + report.price(verdict.price()) + " · "
						+ units(verdict.quantity()) + " sh",
				report.ruleFor(verdict),
				(verdict.profitLossPercent().signum() > 0 ? "+" : "") + plain(verdict.profitLossPercent()) + "%",
				tone(verdict.profitLossPercent()))).toList();
	}

	private static void holdings(List<Block> blocks, PortfolioReport report) {
		blocks.add(new Heading("Holdings", report.holdings().size() + " positions"));
		List<Column> columns = new ArrayList<>(List.of(Column.text("Instrument"), Column.figure("Qty"),
				Column.figure("Avg cost"), Column.figure("Price"), Column.figure("Value"), Column.figure("P/L")));
		columns.addAll(windowColumns(report));
		columns.add(Column.text("Verdict"));
		blocks.add(new Table(null, null, null, columns, report.holdingsByProfit().stream().map(holding -> {
			BigDecimal profit = holding.profitLossPercent();
			List<Cell> cells = new ArrayList<>(List.of(Cell.text(holding.name()),
					Cell.figure(units(holding.quantity()), holding.quantity()),
					Cell.figure(report.priceFigure(holding.averageCost()), holding.averageCost()),
					Cell.figure(report.priceFigure(holding.price()), holding.price()),
					Cell.figure(report.figure(holding.value()), holding.value()),
					Objects.isNull(profit) ? Cell.text(NONE) : Cell.toned(plain(profit) + "%", profit)));
			cells.addAll(windowCells(report, holding.isin()));
			cells.add(new Cell(holding.action() + (holding.muted() ? " (muted)" : ""), switch (holding.action()) {
				case SELL -> "down";
				case BUY -> "up";
				default -> "muted";
			}, null, null, null));
			return new Row(cells, holding.isin(), false);
		}).toList(), 5, true, "Low – high", "No positions."));
		blocks.add(Note.of("SELL / BUY are the levels you set — not advice."));
	}

	private static void watchlist(List<Block> blocks, PortfolioReport report) {
		if (!report.hasWatchlist()) {
			return;
		}
		blocks.add(new Heading("Watchlist", report.watchlist().size() + " instruments"));
		List<Column> columns = new ArrayList<>(List.of(Column.text("Instrument"), Column.figure("Price")));
		columns.addAll(windowColumns(report));
		blocks.add(new Table(null, null, null, columns, report.watchlistByName().stream().map(item -> {
			List<Cell> cells = new ArrayList<>(List.of(Cell.text(Objects.toString(item.name(), item.isin())),
					Cell.figure(report.price(item.price()), item.price())));
			cells.addAll(windowCells(report, item.isin()));
			return new Row(cells, item.isin(), false);
		}).toList(), 0, false, "Low – high", ""));
	}

	private static List<Column> windowColumns(PortfolioReport report) {
		return report.windows().stream()
				.map(window -> new Column(window.label(), false, true, report.isDefaultColumn(window.key()))).toList();
	}

	/** Each window's observed change, its observed range beneath, and where it has none, why. */
	private static List<Cell> windowCells(PortfolioReport report, String isin) {
		List<Cell> cells = new ArrayList<>();
		for (PriceWindow window : report.windows()) {
			WindowChange change = report.pricesFor(isin).change(window.key());
			ObservedRange range = report.pricesFor(isin).range(window.extremesKey());
			boolean known = Objects.nonNull(change) && change.available();
			cells.add(new Cell(known ? plain(change.percent()) + "%" : NONE, known ? tone(change.percent()) : null,
					Objects.isNull(range) || !range.available() ? NONE
							: report.price(range.low()) + " – " + report.price(range.high()),
					known ? change.percent() : null,
					(Objects.isNull(change) ? "no history yet" : known ? "from " + change.baselineOn()
							: change.reason())
							+ (Objects.isNull(range) ? "" : range.available()
									? "; low " + range.lowOn() + ", high " + range.highOn() : "; range: " + range.reason())));
		}
		return cells;
	}

	// Portfolio brief

	public static ReportDocument brief(PortfolioBrief brief, int pageSize) {
		List<Block> blocks = new ArrayList<>();
		if (brief.items().isEmpty()) {
			blocks.add(Note.of(brief.isResearched() ? "This run found no news on your holdings."
					: "No research was supplied in this run, so it says nothing about news on your holdings."));
		}
		else {
			blocks.add(new Heading("News", Objects.isNull(brief.movedFrom()) ? null
					: "price change from the close of " + DAY.format(brief.movedFrom())));
			if (Objects.isNull(brief.movedFrom())) {
				blocks.add(Note.of("No price change is known for that day."));
			}
			blocks.add(new Cards(brief.items().stream().map(item -> new Card(item.isin(), item.name(), null,
					Objects.isNull(item.move()) ? Objects.isNull(brief.movedFrom()) ? null : "–"
							: (item.move().signum() > 0 ? "+" : "") + plain(item.move()) + "%",
					Objects.isNull(item.move()) ? null : tone(item.move()),
					Objects.isNull(item.nextEarnings()) ? null
							: "Next report " + DAY.format(item.nextEarnings()) + ", as the research found it",
					item.news().stream()
							.map(news -> new Link(news.headline() + " — " + news.source(), news.url(),
									sentiment(news.sentiment()))).toList()))
					.toList()));
		}
		return new ReportDocument("Portfolio brief · " + DAY.format(brief.day()), brief.dateline(), blocks,
				pageSize, "Monitors and suggests, never trades.");
	}

	// Shared shapes

	/** Every grouping's periods, turned oldest first for the time axis. */
	private static List<Grain> grains(Function<Granularity, List<Period>> periods) {
		return Stream.of(Granularity.values()).map(granularity -> new Grain(granularity.key(),
				granularity.label(), granularity.heading(), periods.apply(granularity).reversed())).toList();
	}

	/** Rounded once here, so the chart, the list and a chat answer read the same cents. */
	private static Period period(String key, BigDecimal... values) {
		return new Period(key, null, Stream.of(values)
				.map(value -> Objects.isNull(value) || value.scale() <= 0 ? value
						: value.setScale(2, RoundingMode.HALF_UP)).toList(), null, false);
	}

	private static Line line(String text) {
		return new Line(text, null);
	}

	private static String tone(BigDecimal value) {
		return value.signum() >= 0 ? "up" : "down";
	}

	private static Cell count(int value) {
		return Cell.figure(String.valueOf(value), BigDecimal.valueOf(value));
	}

	private static Cell amount(BigDecimal value) {
		return Cell.figure(plain(value), value);
	}

	/** A figure the broker may never have sent: a dash, never a zero it did not state. */
	private static Cell known(boolean known, BigDecimal value) {
		return known ? amount(value) : Cell.text(NONE);
	}

	private static String plain(BigDecimal value) {
		return String.format(Locale.ROOT, "%,.2f", value.setScale(2, RoundingMode.HALF_UP));
	}

	/** A share count, with the fraction a savings plan leaves and no trailing zeros. */
	private static String units(BigDecimal value) {
		BigDecimal shown = value.setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
		return String.format(Locale.ROOT, "%,." + Math.max(0, shown.scale()) + "f", shown);
	}

	/** "€1,000.00", or "-€200.00": the sign before the currency, and none on a figure that rounds to zero. */
	private static String money(String sign, BigDecimal value) {
		BigDecimal rounded = value.setScale(2, RoundingMode.HALF_UP);
		return (rounded.signum() < 0 ? "-" : "") + sign + plain(rounded.abs());
	}

	/** A part of a sum: its sign always shown. */
	private static String signed(String sign, BigDecimal value) {
		return (value.signum() < 0 ? "−" : "+") + money(sign, value.abs());
	}

	private static String words(CashFlowKind kind) {
		return words(kind.name());
	}

	/** "Tax return" for {@code TAX_RETURN}. */
	private static String words(String code) {
		String words = code.toLowerCase(Locale.ROOT).replace('_', ' ');
		return words.isEmpty() ? words : Character.toUpperCase(words.charAt(0)) + words.substring(1);
	}

	private static String foot(String about, String currency) {
		return about + " · " + currency;
	}
}
