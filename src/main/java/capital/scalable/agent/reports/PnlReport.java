package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import capital.scalable.agent.broker.SessionMode;
import capital.scalable.agent.engine.RealizedLedger;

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
		String currency,
		SessionMode sessionMode,
		String agentMode,
		List<RealizedLedger.Sale> sales,
		List<RealizedLedger.Unmatched> unmatched,
		BigDecimal total) {

	public PnlReport {
		sales = List.copyOf(sales);
		unmatched = List.copyOf(unmatched);
	}

	public static PnlReport from(LocalDate date, SessionMode sessionMode, String agentMode,
			RealizedLedger.Report report) {
		return new PnlReport(date, report.currency(), sessionMode, agentMode,
				report.sales(), report.unmatched(), report.total());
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

	/**
	 * One instrument's realized total, largest gain first.
	 *
	 * <p>Proceeds and cost are carried alongside the gain because the gain alone cannot be
	 * checked: €40 realized says nothing about whether it came from €1,040 against €1,000 or
	 * €140 against €100, and those are different facts about a position.
	 */
	public record ByInstrument(String isin, String name, BigDecimal gain, BigDecimal quantity,
			BigDecimal proceeds, BigDecimal cost, int sales) {
	}

	public List<ByInstrument> byInstrument() {
		Map<String, ByInstrument> totals = new LinkedHashMap<>();
		for (RealizedLedger.Sale sale : this.sales) {
			totals.merge(sale.isin(),
					new ByInstrument(sale.isin(), sale.name(), sale.gain(), sale.quantity(),
							sale.proceeds(), sale.cost(), 1),
					(existing, added) -> new ByInstrument(existing.isin(), existing.name(),
							existing.gain().add(added.gain()),
							existing.quantity().add(added.quantity()),
							existing.proceeds().add(added.proceeds()),
							existing.cost().add(added.cost()),
							existing.sales() + added.sales()));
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
	public record ByPeriod(String key, BigDecimal gain, BigDecimal cumulative, int sales) {
	}

	/** One calendar year's realized total, most recent first. */
	public record ByYear(int year, BigDecimal gain, BigDecimal cumulative, int sales) {
	}

	public List<ByYear> byYear() {
		List<ByYear> out = new ArrayList<>();
		for (ByPeriod period : byPeriod(Granularity.YEAR)) {
			out.add(new ByYear(Integer.parseInt(period.key()), period.gain(),
					period.cumulative(), period.sales()));
		}
		return List.copyOf(out);
	}

	/** How periods are grouped. Both exist because a year hides a bad quarter inside a good one. */
	public enum Granularity {
		MONTH,
		YEAR
	}

	public List<ByPeriod> byMonth() {
		return byPeriod(Granularity.MONTH);
	}

	/**
	 * Realized totals per period, most recent first, each carrying the running total.
	 *
	 * <p>The cumulative is accumulated oldest-first and the result is then reversed, so the newest
	 * row's cumulative is the report total. Accumulating in display order would produce a column
	 * that counts backwards and still looks like a running total.
	 */
	public List<ByPeriod> byPeriod(Granularity granularity) {
		Map<String, BigDecimal> gains = new java.util.TreeMap<>();
		Map<String, Integer> counts = new java.util.TreeMap<>();
		for (RealizedLedger.Sale sale : this.sales) {
			String key = keyFor(sale.when(), granularity);
			gains.merge(key, sale.gain(), BigDecimal::add);
			counts.merge(key, 1, Integer::sum);
		}

		List<ByPeriod> ascending = new ArrayList<>();
		BigDecimal running = BigDecimal.ZERO;
		for (Map.Entry<String, BigDecimal> entry : gains.entrySet()) {
			running = running.add(entry.getValue());
			ascending.add(new ByPeriod(entry.getKey(), entry.getValue(), running,
					counts.get(entry.getKey())));
		}
		List<ByPeriod> out = new ArrayList<>(ascending);
		java.util.Collections.reverse(out);
		return List.copyOf(out);
	}

	private static String keyFor(LocalDate when, Granularity granularity) {
		// Zero-padded, because these keys are sorted as text: "2026-9" would sort after
		// "2026-10" and put the running total out of order without anything looking wrong.
		return granularity == Granularity.YEAR ? String.valueOf(when.getYear())
				: "%04d-%02d".formatted(when.getYear(), when.getMonthValue());
	}
}
