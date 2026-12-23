package capital.scalable.agent.reports;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.TradeNormaliserService.CachedLedger;
import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.reports.model.ReportDocument;
import capital.scalable.agent.reports.model.VolumeReport;
import capital.scalable.agent.reports.service.ReportDocumentService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The volume page as the reader gets it, asserted on the document rather than the model. */
class VolumeReportRendererTest extends BaseIT {

	@Autowired
	private ReportDocumentService documents;

	private static final Trade BUY = new Trade(LocalDate.of(2026, 10, 5), "US1", "Alpha",
			Trade.Kind.BUY, BigDecimal.ONE, new BigDecimal("-1000"));

	private static final Trade SELL = new Trade(LocalDate.of(2026, 10, 5), "US1", "Alpha",
			Trade.Kind.SELL, BigDecimal.ONE, new BigDecimal("1180"));

	private static VolumeReport report(SessionMode mode, Map<Trade, BigDecimal> taxes,
			long foreign, Trade... trades) {
		return VolumeReport.from(LocalDate.of(2026, 10, 5), LocalTime.of(23, 15), "EUR", mode,
				"MONITOR", new CachedLedger(List.of(trades), taxes, foreign), 1);
	}

	private static Map<Trade, BigDecimal> taxed() {
		Map<Trade, BigDecimal> taxes = new IdentityHashMap<>();
		taxes.put(SELL, new BigDecimal("70"));
		return taxes;
	}

	@Test
	@DisplayName("the page carries no mode badges: the console shows the session")
	void stampsModes() {
		String text = ReportText.of(this.documents.of(report(SessionMode.UNKNOWN, taxed(), 0, BUY, SELL)));

		assertThat(text).doesNotContain("SC SESSION").doesNotContain("AGENT MONITOR");
	}

	@Test
	@DisplayName("the headline and table carry volume, bought and sold from the model")
	void rendersFigures() {
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL)));

		assertThat(text).contains("€2,250.00").contains("bought €1,000.00")
				.contains("sold €1,250.00").contains("2 trade(s)");
	}

	@Test
	@DisplayName("the chart carries all three series in every grouping")
	void chartsThreeSeries() {
		ReportDocument.Series series = ReportText.series(
				this.documents.of(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL)), "Over time");

		assertThat(series.panels().getFirst().plots()).extracting(ReportDocument.Plot::label)
				.containsExactlyInAnyOrder("Volume", "Bought", "Sold");
		assertThat(series.grains()).extracting(ReportDocument.Grain::key).containsExactly("day", "week", "month", "year");
	}

	@Test
	@DisplayName("the unenriched and foreign notices appear only when there is something to say")
	void noticesFollowTheCounts() {
		String quiet = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL)));
		String loud = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, Map.of(), 3, BUY, SELL)));

		assertThat(quiet).doesNotContain("tax detail has not arrived")
				.doesNotContain("in another currency");
		assertThat(loud).contains("1 sale(s) are counted at the cash they settled for")
				.contains("3 trade(s) in another currency are left out");
	}

	@Test
	@DisplayName("a quiet day says no trades rather than showing zero")
	void quietPeriodsSayNoTrades() {
		Trade old = new Trade(LocalDate.of(2026, 8, 14), "US1", "Alpha", Trade.Kind.BUY,
				BigDecimal.ONE, new BigDecimal("-100"));

		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, Map.of(), 0, old)));

		// This week and this month are empty; the year and Overall hold the August buy, so their
		// "sold €0.00" is a real zero inside a period that traded. There is no Today card.
		assertThat(text.split("No trades\n", -1)).hasSize(3);
		assertThat(text).contains("sold €0.00").doesNotContain("Today");
	}

	@Test
	@DisplayName("Overall leads the headline with every trade held, in place of Today")
	void leadsWithOverall() {
		Trade old = new Trade(LocalDate.of(2025, 3, 14), "US1", "Alpha", Trade.Kind.BUY,
				BigDecimal.ONE, new BigDecimal("-100"));
		String text = ReportText.of(this.documents.of(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL,
				old)));

		// BUY and SELL as in rendersFigures, plus a 100.00 buy from last year.
		assertThat(text).contains("Overall\n€2,350.00\nbought €1,100.00\nup\nsold €1,250.00\ndown\n3 trade(s)");
		assertThat(text.indexOf("Overall")).isLessThan(text.indexOf("This week"));
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		VolumeReport report = report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL);

		assertThat(ReportText.of(this.documents.of(report))).isEqualTo(ReportText.of(this.documents.of(report)));
	}
}
