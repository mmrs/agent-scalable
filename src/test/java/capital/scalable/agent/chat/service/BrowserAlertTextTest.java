package capital.scalable.agent.chat.service;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;

import static org.assertj.core.api.Assertions.assertThat;

/** The browser notification: the desktop banner's reading without what sizes the position. */
class BrowserAlertTextTest {

	private static Verdict verdict(Action action) {
		return new Verdict("US0378331005", "Apple", "AAPL", action, false,
				new BigDecimal("12"), new BigDecimal("292.40"), new BigDecimal("259.19"),
				new BigDecimal("3508.80"), new BigDecimal("398.52"), new BigDecimal("12.8"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	@Test
	@DisplayName("a SELL carries the percentage in the title, the price and the entry below")
	void sell() {
		LocalAlertTextService.Banner banner = LocalAlertTextService.forBrowser(verdict(Action.SELL),
				"EUR", new BigDecimal("10.5"));

		assertThat(banner.title()).isEqualTo("💰 SELL · Apple (AAPL) · +12.8%");
		assertThat(banner.body()).isEqualTo("Now €292.40, Average buy €259.19.");
	}

	@Test
	@DisplayName("a currency without a symbol is written as its code, never as another's symbol")
	void otherCurrency() {
		assertThat(LocalAlertTextService.forBrowser(verdict(Action.SELL), "CHF", null).body())
				.isEqualTo("Now CHF 292.40, Average buy CHF 259.19.");
	}

	@Test
	@DisplayName("a BUY reads the same way, with no share count or P/L")
	void buy() {
		assertThat(LocalAlertTextService.forBrowser(verdict(Action.BUY), "EUR", null).body())
				.isEqualTo("Now €292.40, Average buy €259.19.")
				.doesNotContain("398.52").doesNotContain("12 shares");
	}

	@Test
	@DisplayName("a watch move carries its price in the title, the change and the price it left below")
	void watch() {
		LocalAlertTextService.Banner banner = LocalAlertTextService.forBrowser(
				new WatchBandService.Move("CA82509L1076", "Shopify", "SHOP", new BigDecimal("106.20"),
						new BigDecimal("100.00"), new BigDecimal("6.2"), new BigDecimal("5.0"), "USD"),
				"EUR");

		assertThat(banner.title()).isEqualTo("👀 WATCH ▲ Shopify (SHOP) · $106.20");
		assertThat(banner.body()).isEqualTo("Change +6.2%, Previous $100.00.");
	}
}
