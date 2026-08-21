package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.engine.service.RealizedLedgerService;

/**
 * Realized profit and loss, ready to render.
 *
 * <p>Aggregation happens here rather than in the template, so the same figures can be asserted on
 * directly. Unmatched sales are carried through prominently: a total that quietly excludes sales
 * with no cost basis reads as complete when it is not.
 *
 * @param unmatched sales no purchase in the available history accounts for — never given an
 *     invented basis, and never folded into the total
 */
public record PnlReport(
		LocalDate date,
		LocalTime generatedAt,
		String currency,
		SessionMode sessionMode,
		String agentMode,
		List<RealizedLedgerService.Sale> sales,
		List<RealizedLedgerService.Unmatched> unmatched,
		BigDecimal total,

		/** Broker reads this report cost, stated so the figure above can be judged. */
		long brokerCalls) {

	public PnlReport {
		sales = List.copyOf(sales);
		unmatched = List.copyOf(unmatched);
	}

	/** Without a generation time — the dateline then carries the counts and omits the hour. */
	public PnlReport(LocalDate date, String currency, SessionMode sessionMode, String agentMode,
			List<RealizedLedgerService.Sale> sales, List<RealizedLedgerService.Unmatched> unmatched,
			BigDecimal total) {
		this(date, null, currency, sessionMode, agentMode, sales, unmatched, total, 0);
	}

	public static PnlReport from(LocalDate date, LocalTime generatedAt,
			SessionMode sessionMode, String agentMode, RealizedLedgerService.Report report,
			long brokerCalls) {
		return new PnlReport(date, generatedAt, report.currency(), sessionMode, agentMode,
				report.sales(), report.unmatched(), report.total(), brokerCalls);
	}

	/**
	 * What this file is and when it was made, in the portfolio brief's own wording.
	 *
	 * <p>The counts are here because the headline total cannot be checked without them: a figure
	 * over 672 sales and a figure over 16 are different claims, and the second one silently
	 * understates. Unmatched sales are named for the same reason they are named in the body.
	 */
	public String dateline() {
		String when = Objects.isNull(this.generatedAt) ? ""
				: "generated %02d:%02d · ".formatted(this.generatedAt.getHour(),
						this.generatedAt.getMinute());
		// Stated for the same reason the brief states its own: a figure whose price is hidden cannot
		// be judged. Small now that the history comes from the sync's cache rather than a paging of
		// the whole account — and with caching off the count is the paging, which is the point.
		String cost = this.brokerCalls <= 0 ? "" : "%d CLI calls · ".formatted(this.brokerCalls);
		String line = when + cost + "%d sale(s)".formatted(this.sales.size());
		return this.unmatched.isEmpty() ? line
				: line + " · %d without a matching purchase".formatted(this.unmatched.size());
	}

	public String sessionBadge() {
		return this.sessionMode.label();
	}

	public boolean hasUnmatched() {
		return !this.unmatched.isEmpty();
	}

	public boolean hasSales() {
		return !this.sales.isEmpty();
	}

	/** Sales whose withheld tax is stored — the coverage the net figure below must state. */
	public long enrichedSales() {
		return this.sales.stream()
				.filter(sale -> Objects.nonNull(sale.tax())).count();
	}

	public boolean hasKnownTax() {
		return enrichedSales() > 0;
	}

	/** Stored withholding only, summed — never an estimate. */
	public BigDecimal knownTax() {
		return this.sales.stream().map(RealizedLedgerService.Sale::tax)
				.filter(Objects::nonNull)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	/**
	 * The total before withholding — settled total plus stored tax. The settled total is
	 * already net: a settled amount is the cash that moved after the broker's deduction.
	 */
	public BigDecimal grossBeforeWithholding() {
		return this.total.add(knownTax());
	}

	/**
	 * The currency as a sign where one is known, and as its code where it is not.
	 *
	 * <p>Falling back to the code rather than to a guessed glyph: an unknown currency printed with
	 * the wrong sign is a figure that reads as a different amount of a different thing, which is
	 * worse than the three letters it replaced.
	 */
	public String currencySign() {
		return switch (Objects.isNull(this.currency) ? ""
				: this.currency.toUpperCase(Locale.ROOT)) {
			case "EUR" -> "€";
			case "USD" -> "$";
			case "GBP" -> "£";
			case "CHF" -> "CHF";
			default -> this.currency;
		};
	}

	/**
	 * One instrument's realized total, largest gain first.
	 *
	 * <p>Proceeds and cost are carried alongside the gain because the gain alone cannot be
	 * checked: €40 realized says nothing about whether it came from €1,040 against €1,000 or
	 * €140 against €100, and those are different facts about a position.
	 */
	/**
	 * @param taxWithheld stored withholding summed over this name's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByInstrument(String isin, String name, BigDecimal gain, BigDecimal quantity,
			BigDecimal proceeds, BigDecimal cost, int sales, BigDecimal taxWithheld,
			int taxedSales) {

		/** Absent tax must never render as 0.00: unknown and asked-and-none are different. */
		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	public List<ByInstrument> byInstrument() {
		Map<String, ByInstrument> totals = new LinkedHashMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			BigDecimal tax = Objects.isNull(sale.tax()) ? BigDecimal.ZERO : sale.tax();
			int taxed = Objects.isNull(sale.tax()) ? 0 : 1;
			totals.merge(sale.isin(),
					new ByInstrument(sale.isin(), sale.name(), sale.gain(), sale.quantity(),
							sale.proceeds(), sale.cost(), 1, tax, taxed),
					(existing, added) -> new ByInstrument(existing.isin(), existing.name(),
							existing.gain().add(added.gain()),
							existing.quantity().add(added.quantity()),
							existing.proceeds().add(added.proceeds()),
							existing.cost().add(added.cost()),
							existing.sales() + added.sales(),
							existing.taxWithheld().add(added.taxWithheld()),
							existing.taxedSales() + added.taxedSales()));
		}
		List<ByInstrument> out = new ArrayList<>(totals.values());
		out.sort(Comparator.comparing(ByInstrument::gain).reversed());
		return List.copyOf(out);
	}

	/**
	 * One period's realized total, with the running total to date.
	 *
	 * @param cumulative every period up to and including this one. Computed here rather than in
	 *     the template because it depends on the order of the whole series, and a running total
	 *     assembled during rendering is one that silently changes when the table is re-sorted.
	 */
	/**
	 * @param taxWithheld stored withholding summed over the period's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByPeriod(String key, BigDecimal gain, BigDecimal cumulative, int sales,
			BigDecimal taxWithheld, int taxedSales) {

		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	/**
	 * One calendar year's realized total, most recent first.
	 *
	 * <p>The gross halves exist because withholding is charged per winning sale and refunded per
	 * losing one, so a tax display legitimately reads higher than the net — a comparison the net
	 * alone cannot support, and day-level series cannot either: they net inside each day.
	 *
	 * @param grossGains the year's winning sales summed alone
	 * @param grossLosses the losing sales alone, negative or zero
	 */
	/**
	 * @param taxWithheld stored withholding summed over the year's sales; refunds negative
	 * @param taxedSales how many of them carry a stored figure — zero means unknown, not none
	 */
	public record ByYear(int year, BigDecimal gain, BigDecimal grossGains, BigDecimal grossLosses,
			BigDecimal cumulative, int sales, BigDecimal taxWithheld, int taxedSales) {

		public boolean taxKnown() {
			return this.taxedSales > 0;
		}
	}

	public List<ByYear> byYear() {
		Map<Integer, BigDecimal> gains = new TreeMap<>();
		Map<Integer, BigDecimal> losses = new TreeMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			Map<Integer, BigDecimal> side = sale.gain().signum() >= 0 ? gains : losses;
			side.merge(sale.when().getYear(), sale.gain(), BigDecimal::add);
		}
		List<ByYear> out = new ArrayList<>();
		for (ByPeriod period : byPeriod(Granularity.YEAR)) {
			int year = Integer.parseInt(period.key());
			out.add(new ByYear(year, period.gain(),
					gains.getOrDefault(year, BigDecimal.ZERO),
					losses.getOrDefault(year, BigDecimal.ZERO),
					period.cumulative(), period.sales(),
					// Straight off the period row: one tax aggregation, so the year strip and
					// the month table can never disagree.
					period.taxWithheld(), period.taxedSales()));
		}
		return List.copyOf(out);
	}

	/** The report date's own year, present once any sale has landed in it. */
	public Optional<ByYear> currentYear() {
		return byYear().stream()
				.filter(year -> year.year() == this.date.getYear())
				.findFirst();
	}

	/**
	 * One instrument's share of the current year's losing sales.
	 *
	 * <p>Exists because the by-instrument table cannot answer this: it nets a name's losses away
	 * inside its total, so €2 226 of losing sales showed while only €267 of net-negative names did
	 * — and the difference read as an error rather than as exits below cost inside net winners.
	 *
	 * @param worstSale the single worst exit, dated, so a surprising total names a transaction
	 */
	public record YearLoss(String isin, String name, BigDecimal loss, int sales,
			BigDecimal worstSale, LocalDate worstOn) {
	}

	/** The current year's losing sales by instrument, worst total first. */
	public List<YearLoss> currentYearLosses() {
		Map<String, YearLoss> byName = new LinkedHashMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			if (sale.when().getYear() != this.date.getYear() || sale.gain().signum() >= 0) {
				continue;
			}
			byName.merge(sale.isin(),
					new YearLoss(sale.isin(), sale.name(), sale.gain(), 1, sale.gain(),
							sale.when()),
					(existing, added) -> new YearLoss(existing.isin(), existing.name(),
							existing.loss().add(added.loss()), existing.sales() + 1,
							existing.worstSale().min(added.worstSale()),
							existing.worstSale().compareTo(added.worstSale()) <= 0
									? existing.worstOn() : added.worstOn()));
		}
		List<YearLoss> out = new ArrayList<>(byName.values());
		out.sort(Comparator.comparing(YearLoss::loss));
		return List.copyOf(out);
	}

	/**
	 * How periods are grouped.
	 *
	 * <p>All four exist because each hides the one below it: a year hides a bad quarter inside a
	 * good one, and a month hides the single day that made it.
	 */
	public enum Granularity {
		DAY,
		WEEK,
		MONTH,
		YEAR
	}

	public List<ByPeriod> byMonth() {
		return byPeriod(Granularity.MONTH);
	}

	/**
	 * Both groupings, for the page to switch between without a rebuild.
	 *
	 * <p>Serialised into the page rather than fetched: a report is a file that has to keep working
	 * from a mail attachment, an archive folder, or a phone with no route back to this server. The
	 * figures are the same ones the tables render — the page picks a grouping, never a number.
	 */
	public Map<String, List<ByPeriod>> series() {
		Map<String, List<ByPeriod>> out = new LinkedHashMap<>();
		for (Granularity granularity : Granularity.values()) {
			out.put(granularity.name().toLowerCase(Locale.ROOT),
					byPeriod(granularity).stream().map(PnlReport::rounded).toList());
		}
		return out;
	}

	/**
	 * Scaled before serialisation, so the page formats a figure rather than rounding one.
	 *
	 * <p>Sent raw, a gain of 1452.025 reaches JavaScript as a double and is rounded there by different
	 * rules than the renderer applies — the table said 1,452.02 and the chart beside it said 1,452.03. A
	 * one-cent disagreement between two numbers on one page makes both unreliable and neither checkable.
	 *
	 * <p>Rounding here leaves exactly one rounding, done in the engine's own arithmetic.
	 */
	private static ByPeriod rounded(ByPeriod period) {
		return new ByPeriod(period.key(),
				period.gain().setScale(2, RoundingMode.HALF_UP),
				period.cumulative().setScale(2, RoundingMode.HALF_UP),
				period.sales(),
				period.taxWithheld().setScale(2, RoundingMode.HALF_UP),
				period.taxedSales());
	}

	/**
	 * Realized totals per period, most recent first, each carrying the running total.
	 *
	 * <p>The cumulative is accumulated oldest-first and the result is then reversed, so the newest
	 * row's cumulative is the report total. Accumulating in display order would produce a column
	 * that counts backwards and still looks like a running total.
	 */
	public List<ByPeriod> byPeriod(Granularity granularity) {
		Map<String, BigDecimal> gains = new TreeMap<>();
		Map<String, Integer> counts = new TreeMap<>();
		Map<String, BigDecimal> taxes = new TreeMap<>();
		Map<String, Integer> taxed = new TreeMap<>();
		for (RealizedLedgerService.Sale sale : this.sales) {
			String key = keyFor(sale.when(), granularity);
			gains.merge(key, sale.gain(), BigDecimal::add);
			counts.merge(key, 1, Integer::sum);
			if (Objects.nonNull(sale.tax())) {
				taxes.merge(key, sale.tax(), BigDecimal::add);
				taxed.merge(key, 1, Integer::sum);
			}
		}

		List<ByPeriod> ascending = new ArrayList<>();
		BigDecimal running = BigDecimal.ZERO;
		for (Map.Entry<String, BigDecimal> entry : gains.entrySet()) {
			running = running.add(entry.getValue());
			ascending.add(new ByPeriod(entry.getKey(), entry.getValue(), running,
					counts.get(entry.getKey()),
					taxes.getOrDefault(entry.getKey(), BigDecimal.ZERO),
					taxed.getOrDefault(entry.getKey(), 0)));
		}
		List<ByPeriod> out = new ArrayList<>(ascending);
		Collections.reverse(out);
		return List.copyOf(out);
	}

	private static String keyFor(LocalDate when, Granularity granularity) {
		// Zero-padded, because these keys are sorted as text: "2026-9" would sort after
		// "2026-10" and put the running total out of order without anything looking wrong.
		return switch (granularity) {
			case YEAR -> String.valueOf(when.getYear());
			case MONTH -> "%04d-%02d".formatted(when.getYear(), when.getMonthValue());
			// ISO week, with ISO's own week-based year: the days around New Year belong to a week
			// that can sit in the adjacent year, and pairing an ISO week number with the calendar
			// year would file 29 December 2025 under 2025-W01 — a week that runs in 2026.
			case WEEK -> "%04d-W%02d".formatted(
					when.get(IsoFields.WEEK_BASED_YEAR),
					when.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
			case DAY -> when.toString();
		};
	}
}
