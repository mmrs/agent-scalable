package capital.scalable.agent.reports.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService.CachedLedger;
import capital.scalable.agent.engine.model.Trade;

import static org.assertj.core.api.Assertions.assertThat;

/** What the volume report counts, and what it refuses to invent. */
class VolumeReportTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 10, 5);

	/** Signed as the broker signs it: a buy is cash out, so negative. */
	private static Trade buy(String when, String amount) {
		return new Trade(LocalDate.parse(when), "US1", "Alpha", Trade.Kind.BUY, BigDecimal.ONE,
				new BigDecimal(amount).negate());
	}

	private static Trade sell(String when, String settled) {
		return new Trade(LocalDate.parse(when), "US1", "Alpha", Trade.Kind.SELL, BigDecimal.ONE,
				new BigDecimal(settled));
	}

	private static VolumeReport report(List<Trade> trades, Map<Trade, BigDecimal> taxes,
			long foreign) {
		return VolumeReport.from(TODAY, LocalTime.of(23, 15), "EUR", SessionMode.READ_ONLY,
				"MONITOR", new CachedLedger(trades, taxes, foreign), 1);
	}

	private static Map<Trade, BigDecimal> taxes(Object... pairs) {
		Map<Trade, BigDecimal> out = new IdentityHashMap<>();
		for (int i = 0; i < pairs.length; i += 2) {
			out.put((Trade) pairs[i], new BigDecimal((String) pairs[i + 1]));
		}
		return out;
	}

	@Test
	@DisplayName("a sale counts at its value before withholding, and volume is bought plus sold")
	void countsSalesBeforeWithholding() {
		Trade bought = buy("2026-10-01", "1000");
		Trade sold = sell("2026-10-02", "1180");

		VolumeReport.ByPeriod month = report(List.of(bought, sold), taxes(sold, "70"), 0)
				.current(Granularity.MONTH).orElseThrow();

		assertThat(month.bought()).isEqualByComparingTo("1000");
		assertThat(month.sold()).isEqualByComparingTo("1250");
		assertThat(month.volume()).isEqualByComparingTo("2250");
		assertThat(month.trades()).isEqualTo(2);
	}

	@Test
	@DisplayName("a sale without its tax detail counts at settled cash and is counted as such")
	void disclosesSalesWithoutTax() {
		Trade enriched = sell("2026-10-02", "1180");
		Trade pending = sell("2026-10-03", "500");

		VolumeReport report = report(List.of(enriched, pending), taxes(enriched, "70"), 0);

		assertThat(report.settledOnly()).isEqualTo(1);
		assertThat(report.current(Granularity.MONTH).orElseThrow().sold())
				.isEqualByComparingTo("1750");
	}

	@Test
	@DisplayName("every sale enriched leaves nothing to disclose")
	void nothingToDiscloseWhenEnriched() {
		Trade sold = sell("2026-10-02", "1180");

		assertThat(report(List.of(sold), taxes(sold, "70"), 0).settledOnly()).isZero();
	}

	@Test
	@DisplayName("a tax refund is used exactly as stored, as the P&L uses it")
	void appliesARefundAsStored() {
		// A losing sale is refunded withholding, which the store keeps negative.
		Trade sold = sell("2026-10-02", "830");

		assertThat(report(List.of(sold), taxes(sold, "-30"), 0)
				.current(Granularity.MONTH).orElseThrow().sold())
				.isEqualByComparingTo("800");
	}

	@Test
	@DisplayName("foreign-currency trades are carried as a count, never summed")
	void carriesTheForeignCount() {
		VolumeReport report = report(List.of(buy("2026-10-01", "100")), Map.of(), 2);

		assertThat(report.foreignCurrencyTrades()).isEqualTo(2);
		assertThat(report.current(Granularity.MONTH).orElseThrow().volume())
				.isEqualByComparingTo("100");
	}

	@Test
	@DisplayName("Sunday and Monday fall in different ISO weeks")
	void splitsIsoWeeks() {
		VolumeReport report = report(
				List.of(buy("2026-10-04", "100"), buy("2026-10-05", "200")), Map.of(), 0);

		assertThat(report.byPeriod(Granularity.WEEK))
				.extracting(VolumeReport.ByPeriod::key)
				.containsExactly("2026-W41", "2026-W40");
	}

	@Test
	@DisplayName("a period with no trade is absent, not a zero row")
	void emptyPeriodsAreAbsent() {
		VolumeReport report = report(List.of(buy("2026-08-14", "100")), Map.of(), 0);

		assertThat(report.current(Granularity.DAY)).isEmpty();
		assertThat(report.current(Granularity.MONTH)).isEmpty();
		assertThat(report.current(Granularity.YEAR)).isPresent();
		assertThat(report.byPeriod(Granularity.MONTH)).extracting(VolumeReport.ByPeriod::key)
				.containsExactly("2026-08");
	}

	@Test
	@DisplayName("figures are rounded once, so volume is exactly bought plus sold as shown")
	void roundsOnce() {
		VolumeReport.ByPeriod day = report(
				List.of(buy("2026-10-05", "0.005"), sell("2026-10-05", "0.005")), Map.of(), 0)
				.current(Granularity.DAY).orElseThrow();

		assertThat(day.volume()).isEqualByComparingTo(day.bought().add(day.sold()));
		assertThat(day.volume().scale()).isEqualTo(2);
	}

	@Test
	@DisplayName("each grouping carries a chart with all three series")
	void chartsThreeSeries() {
		String chart = report(List.of(buy("2026-10-01", "100"), sell("2026-10-02", "50")),
				Map.of(), 0).grains().get(2).chart();

		assertThat(chart).contains("class=\"volline\"").contains("class=\"buyline\"")
				.contains("class=\"sellline\"");
	}
}
