package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.Trade;
import capital.scalable.agent.engine.service.RealizedLedgerService.Report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.data.Offset.offset;

/**
 * FIFO decides which purchase a sale is measured against, so a bug here misstates a tax figure —
 * plausibly, and in a direction nobody notices.
 */
class RealizedLedgerServiceTest {

	private static final String ISIN = "US0378331005";

	private final RealizedLedgerService ledger = new RealizedLedgerService();

	private static Trade buy(String day, String quantity, String amount) {
		return new Trade(LocalDate.parse(day), ISIN, "Test Co", Trade.Kind.BUY,
				new BigDecimal(quantity), new BigDecimal(amount));
	}

	private static Trade sell(String day, String quantity, String amount) {
		return new Trade(LocalDate.parse(day), ISIN, "Test Co", Trade.Kind.SELL,
				new BigDecimal(quantity), new BigDecimal(amount));
	}

	private Report compute(Trade... trades) {
		// Map.of(), stated: these scenarios are about the pairing, not about withholding.
		return this.ledger.compute(List.of(trades), "EUR", Map.of());
	}

	@Nested
	@DisplayName("matching order")
	class Ordering {

		@Test
		@DisplayName("a sale consumes the oldest buy first, not the cheapest")
		void oldestFirst() {
			// 10 @ 10 then 10 @ 20; selling 10 @ 30 must match the 10s, gaining 200 — not the
			// 20s, which would gain 100 and understate the result.
			Report report = compute(
					buy("2026-01-01", "10", "100"),
					buy("2026-02-01", "10", "200"),
					sell("2026-03-01", "10", "300"));

			assertThat(report.sales()).hasSize(1);
			assertThat(report.sales().get(0).cost()).isEqualByComparingTo("100");
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("200");
		}

		@Test
		@DisplayName("a sale spanning two lots blends their costs")
		void spansLots() {
			Report report = compute(
					buy("2026-01-01", "10", "100"),
					buy("2026-02-01", "10", "200"),
					sell("2026-03-01", "15", "450"));

			// 10 @ 10 plus 5 @ 20 = 200 cost against 450 proceeds.
			assertThat(report.sales().get(0).cost()).isEqualByComparingTo("200");
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("250");
		}

		@Test
		@DisplayName("a later sale uses what the earlier one left behind")
		void remainderCarriesForward() {
			Report report = compute(
					buy("2026-01-01", "10", "100"),
					buy("2026-02-01", "10", "200"),
					sell("2026-03-01", "5", "150"),
					sell("2026-04-01", "10", "300"));

			assertThat(report.sales()).hasSize(2);
			// Second sale: the remaining 5 @ 10, then 5 @ 20 = 150.
			assertThat(report.sales().get(1).cost()).isEqualByComparingTo("150");
		}

		@Test
		@DisplayName("lots are kept per instrument, never pooled")
		void perInstrument() {
			Trade otherBuy = new Trade(LocalDate.parse("2026-01-01"), "NL0010273215", "Other",
					Trade.Kind.BUY, new BigDecimal("10"), new BigDecimal("1000"));
			Report report = compute(otherBuy, buy("2026-02-01", "10", "100"),
					sell("2026-03-01", "10", "300"));

			// Matching the cheap Test Co lot, not the expensive other instrument.
			assertThat(report.sales().get(0).cost()).isEqualByComparingTo("100");
		}
	}

	@Nested
	@DisplayName("what cannot be computed")
	class Unmatched {

		@Test
		@DisplayName("a sale with no buy is reported, never given an invented basis")
		void noBuyAtAll() {
			Report report = compute(sell("2026-03-01", "10", "300"));

			assertThat(report.sales()).isEmpty();
			assertThat(report.unmatched()).hasSize(1);
			assertThat(report.unmatched().get(0).quantity()).isEqualByComparingTo("10");
			assertThat(report.total()).isEqualByComparingTo("0");
		}

		@Test
		@DisplayName("a partially covered sale reports both halves")
		void partiallyCovered() {
			Report report = compute(
					buy("2026-01-01", "4", "40"),
					sell("2026-03-01", "10", "300"));

			assertThat(report.sales()).hasSize(1);
			assertThat(report.sales().get(0).quantity()).isEqualByComparingTo("4");
			assertThat(report.unmatched()).hasSize(1);
			assertThat(report.unmatched().get(0).quantity()).isEqualByComparingTo("6");
		}

		@Test
		@DisplayName("a zero-quantity trade is skipped rather than dividing by zero")
		void zeroQuantity() {
			assertThat(compute(buy("2026-01-01", "0", "0")).sales()).isEmpty();
		}
	}

	@Nested
	@DisplayName("the figures")
	class Figures {

		@Test
		@DisplayName("the broker's amounts are used exactly as given")
		void amountsAreUsedAsGiven() {
			// Gross of fees on both sides: 105 paid for 10 shares, 195 received for the same 10.
			Report report = compute(buy("2026-01-01", "10", "105"), sell("2026-02-01", "10", "195"));
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("90");
		}

		@Test
		@DisplayName("a loss is reported as a loss, not an absolute value")
		void lossStaysNegative() {
			Report report = compute(buy("2026-01-01", "10", "300"), sell("2026-02-01", "10", "100"));
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("-200");
			assertThat(report.total()).isEqualByComparingTo("-200");
		}

		@Test
		@DisplayName("the sign of the broker's amount does not change the result")
		void amountSignIsIrrelevant() {
			Report negative = compute(buy("2026-01-01", "10", "-100"), sell("2026-02-01", "10", "300"));
			Report positive = compute(buy("2026-01-01", "10", "100"), sell("2026-02-01", "10", "300"));
			assertThat(negative.sales().get(0).gain())
					.isEqualByComparingTo(positive.sales().get(0).gain());
		}

		@Test
		@DisplayName("gain percent is null on a zero cost basis rather than infinite")
		void zeroCostBasis() {
			Report report = compute(buy("2026-01-01", "10", "0"), sell("2026-02-01", "10", "300"));
			assertThat(report.sales().get(0).gainPercent()).isNull();
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("300");
		}

		@Test
		@DisplayName("non-terminating division rounds rather than throwing, and stays negligible")
		void nonTerminatingDivisionRounds() {
			// 3 shares for 10 is 3.333… per share. BigDecimal division must be given a scale or
			// it throws ArithmeticException; with DECIMAL128 it rounds instead, so multiplying
			// back yields 10.000000000000000000000000000000002 rather than exactly 10.
			//
			// This is the limit of design D8: BigDecimal removes the everyday epsilon case (a
			// percentage of a round number) but not division that has no exact decimal form.
			// Derived money is therefore compared within a tolerance, never bit-for-bit.
			Report report = compute(buy("2026-01-01", "3", "10"), sell("2026-02-01", "3", "20"));
			assertThat(report.sales().get(0).gain())
					.isCloseTo(new BigDecimal("10"), offset(
							new BigDecimal("0.0000001")));
		}

		@Test
		@DisplayName("division that has an exact decimal form stays exact")
		void terminatingDivisionIsExact() {
			// The case that actually decides verdicts: quarters, halves and percentages of round
			// numbers divide exactly, which is why the threshold boundary needs no epsilon.
			Report report = compute(buy("2026-01-01", "4", "10"), sell("2026-02-01", "4", "20"));
			assertThat(report.sales().get(0).gain()).isEqualByComparingTo("10");
		}

		@Test
		@DisplayName("sales come back in date order")
		void salesAreChronological() {
			Report report = compute(
					buy("2026-01-01", "30", "300"),
					sell("2026-02-01", "10", "150"),
					sell("2026-03-01", "10", "150"));
			assertThat(report.sales()).extracting(RealizedLedgerService.Sale::when)
					.isSorted();
		}
	}
	@Test
	@DisplayName("stored tax makes the gross derivable per sale; the rest stay tax-unknown, never tax-zero")
	void taxMakesGrossDerivableWhereStored() {
		Trade taxed = sell("2026-08-20", "20", "542.09");
		Trade untaxed = sell("2026-08-21", "10", "300");
		Map<Trade, BigDecimal> taxes = new IdentityHashMap<>();
		taxes.put(taxed, new BigDecimal("19.51"));

		Report report = this.ledger.compute(
				List.of(buy("2026-08-19", "30", "-731.40"), taxed, untaxed), "EUR", taxes);

		assertThat(report.sales()).hasSize(2);
		var first = report.sales().get(0);
		var second = report.sales().get(1);
		assertThat(first.tax()).isEqualByComparingTo("19.51");
		// Proceeds are settled cash, already net of withholding: gross is derived by ADDING
		// the stored tax back, never by subtracting it a second time.
		assertThat(first.grossGain()).isEqualByComparingTo(first.gain().add(new BigDecimal("19.51")));
		assertThat(second.tax()).as("no stored figure, no figure").isNull();
		assertThat(second.grossGain()).as("gross is never fabricated from missing data").isNull();
		assertThat(report.enrichedSales()).isEqualTo(1);
		assertThat(report.knownTax()).isEqualByComparingTo("19.51");
		assertThat(report.grossBeforeWithholding())
				.isEqualByComparingTo(report.total().add(new BigDecimal("19.51")));
	}

	@Test
	@DisplayName("a partially matched sale stays tax-unknown — its tax covers shares the ledger did not pair")
	void partialMatchStaysTaxUnknown() {
		Trade oversold = sell("2026-08-20", "20", "560");
		Map<Trade, BigDecimal> taxes = new IdentityHashMap<>();
		taxes.put(oversold, new BigDecimal("19.51"));

		// Only 5 of the 20 shares have a matching buy; the broker's tax covers all 20.
		Report report = this.ledger.compute(
				List.of(buy("2026-08-19", "5", "-120"), oversold), "EUR", taxes);

		assertThat(report.sales()).hasSize(1);
		assertThat(report.sales().get(0).tax())
				.as("attaching whole-sale tax to a partial gain would misstate the gross")
				.isNull();
		assertThat(report.knownTax()).isEqualByComparingTo(BigDecimal.ZERO);
		assertThat(report.enrichedSales()).isZero();
	}

}
