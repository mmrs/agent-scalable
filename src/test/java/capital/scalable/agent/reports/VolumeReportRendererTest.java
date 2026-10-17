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
import capital.scalable.agent.reports.model.VolumeReport;
import capital.scalable.agent.reports.service.ReportRendererService;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** The volume page as the reader gets it, asserted on the document rather than the model. */
class VolumeReportRendererTest extends BaseIT {

	@Autowired
	private ReportRendererService renderer;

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
	@DisplayName("the session mode and agent mode are stamped, UNKNOWN as UNKNOWN")
	void stampsModes() {
		String html = this.renderer.render(report(SessionMode.UNKNOWN, taxed(), 0, BUY, SELL));

		assertThat(html).contains("SC SESSION UNKNOWN").contains("AGENT MONITOR")
				.doesNotContain("SC SESSION READ-ONLY");
	}

	@Test
	@DisplayName("the headline and table carry volume, bought and sold from the model")
	void rendersFigures() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL));

		assertThat(html).contains("€2,250.00").contains("bought €1,000.00")
				.contains("sold €1,250.00").contains("2 trade(s)");
	}

	@Test
	@DisplayName("every grouping's static chart carries all three series and the legend names them")
	void chartsThreeSeries() {
		String html = this.renderer.render(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL));

		assertThat(html).contains("<polyline class=\"volline\"")
				.contains("<polyline class=\"buyline\"").contains("<polyline class=\"sellline\"");
		assertThat(html).contains(">Volume</span>").contains(">Bought</span>")
				.contains(">Sold</span>");
		assertThat(html).contains("data-grain=\"day\"").contains("data-grain=\"week\"")
				.contains("data-grain=\"month\"").contains("data-grain=\"year\"");
	}

	@Test
	@DisplayName("the unenriched and foreign notices appear only when there is something to say")
	void noticesFollowTheCounts() {
		String quiet = this.renderer.render(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL));
		String loud = this.renderer.render(report(SessionMode.READ_ONLY, Map.of(), 3, BUY, SELL));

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

		String html = this.renderer.render(report(SessionMode.READ_ONLY, Map.of(), 0, old));

		// This week and this month are empty; the year and Overall hold the August buy, so their
		// "sold €0.00" is a real zero inside a period that traded. There is no Today card.
		assertThat(html.split(">No trades<", -1)).hasSize(3);
		assertThat(html).contains("sold €0.00").doesNotContain(">Today<");
	}

	@Test
	@DisplayName("Overall leads the headline with every trade held, in place of Today")
	void leadsWithOverall() {
		Trade old = new Trade(LocalDate.of(2025, 3, 14), "US1", "Alpha", Trade.Kind.BUY,
				BigDecimal.ONE, new BigDecimal("-100"));
		String html = this.renderer.render(report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL,
				old));

		// BUY and SELL as in rendersFigures, plus a 100.00 buy from last year.
		assertThat(html).containsPattern("<div class=\"k\">Overall</div>\\s*"
				+ "<div class=\"v\">€2,350.00</div>\\s*<div class=\"split bought\">bought €1,100.00</div>\\s*"
				+ "<div class=\"split sold\">sold €1,250.00</div>\\s*<div class=\"split\">3 trade\\(s\\)</div>");
		assertThat(html.indexOf(">Overall<")).isLessThan(html.indexOf(">This week<"));
	}

	@Test
	@DisplayName("the same report renders identically twice")
	void renderingIsDeterministic() {
		VolumeReport report = report(SessionMode.READ_ONLY, taxed(), 0, BUY, SELL);

		assertThat(this.renderer.render(report)).isEqualTo(this.renderer.render(report));
	}
}
