package capital.scalable.agent.chat.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.schedule.model.EarningsHit;
import capital.scalable.agent.schedule.model.EarningsReaction;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The earnings card, character for character against the retired renderer.
 *
 * <p>Every expected string here was derived from {@code alerts.Alert._telegram_earnings_text} in
 * the Python system, not from this port's output. That direction matters: a baseline captured from
 * the code under test proves only that the code agrees with itself.
 *
 * <p>The user has received this message several times a day for months, so a port that conveys the
 * same facts in a different shape is a change they did not ask for.
 */
class EarningsTextParityTest {

	private static EarningsHit hit(boolean reported, BigDecimal change, BigDecimal price,
			BigDecimal previous, String currency, BigDecimal estimate, BigDecimal actual,
			BigDecimal portfolio, boolean held) {
		return new EarningsHit("US0378331005", "Apple Inc", "AAPL", "today", reported, false,
				change, price, previous, 1, currency, estimate, actual, portfolio, held);
	}

	@Test
	@DisplayName("pending, move only — the shape most cards take")
	void pending() {
		String card = EarningsTextService.forHit(hit(false, new BigDecimal("1.23"), null, null, null,
				null, null, null, false));

		assertThat(card).isEqualTo("""
				📅 <b>Apple</b> <code>$AAPL</code>
				⏳ Reports today. <b>+1.2%</b> last close.""");
	}

	@Test
	@DisplayName("reported carries the past tense and the actual figure")
	void reported() {
		String card = EarningsTextService.forHit(hit(true, new BigDecimal("-2.51"), null, null, null,
				new BigDecimal("1.4"), new BigDecimal("1.62"), null, true));

		assertThat(card).isEqualTo("""
				📅 ❗<b>HOLDING</b> <b>Apple</b> <code>$AAPL</code>
				✅ Reported today. <b>-2.5%</b> last close.
				EPS estimate <b>+1.40</b>, actual <b>+1.62</b>""");
	}

	@Test
	@DisplayName("an exact tie rounds half-up, which the retired renderer only appeared not to do")
	void exactTie() {
		// Python printed -2.5 for this, because the double it formatted was fractionally under
		// the tie. The divergence is deliberate and is the same call as not porting _EPSILON.
		assertThat(EarningsTextService.forHit(hit(true, new BigDecimal("-2.55"), null, null, null, null,
				null, null, true))).contains("<b>-2.6%</b>");
	}

	@Test
	@DisplayName("an estimate with no actual is shown alone, even once reported")
	void estimateWithoutActual() {
		String card = EarningsTextService.forHit(hit(true, new BigDecimal("0.4"), null, null, null,
				new BigDecimal("-0.31"), null, null, true));

		assertThat(card).contains("EPS estimate <b>-0.31</b>").doesNotContain("actual");
	}

	@Test
	@DisplayName("EPS figures carry their own currency, which need not be the price's")
	void epsCurrency() {
		// Not from the retired renderer: SK Hynix's estimate arrived in won with no label.
		EarningsHit won = new EarningsHit("US78392B2060", "SK HYNIX INC.", "SKHY", "today", true,
				false, new BigDecimal("4.1"), null, null, 1, "USD", new BigDecimal("84254.5384"),
				new BigDecimal("90000"), "KRW", null, true);

		assertThat(EarningsTextService.forHit(won))
				.contains("EPS estimate KRW <b>+84254.54</b>, actual KRW <b>+90000.00</b>");
		assertThat(LocalAlertTextService.forEarnings(won).body())
				.contains("EPS estimate KRW ");
	}

	@Test
	@DisplayName("price line appears only when both prices are known, and carries the currency")
	void priceLine() {
		String card = EarningsTextService.forHit(hit(false, new BigDecimal("1.0"),
				new BigDecimal("1234.5"), new BigDecimal("1200"), "USD", null, null, null, false));

		assertThat(card).isEqualTo("""
				📅 <b>Apple</b> <code>$AAPL</code>
				⏳ Reports today. <b>+1.0%</b> last close.
				USD <b>1,234.50</b> now, USD <b>1,200.00</b> (-1 day(s) ago)""");
	}

	@Test
	@DisplayName("one price alone is not enough for the line — a half-known move is not shown")
	void halfKnownPrice() {
		String card = EarningsTextService.forHit(hit(false, new BigDecimal("1.0"),
				new BigDecimal("1234.5"), null, "USD", null, null, null, false));

		assertThat(card).doesNotContain("now,");
	}

	@Test
	@DisplayName("an unknown move says so rather than reading as zero")
	void unknownMove() {
		String card = EarningsTextService.forHit(hit(false, null, null, null, null, null, null, null,
				true));

		assertThat(card).isEqualTo("""
				📅 ❗<b>HOLDING</b> <b>Apple</b> <code>$AAPL</code>
				⏳ Reports today. last-close move unavailable.""");
	}

	@Test
	@DisplayName("the portfolio line is the last one, and only for a held name")
	void portfolioLine() {
		String card = EarningsTextService.forHit(hit(false, new BigDecimal("1.0"), null, null, null, null,
				null, new BigDecimal("23.45"), true));

		assertThat(card).endsWith("Portfolio <b>+23.5%</b>");

		assertThat(EarningsTextService.forHit(hit(false, new BigDecimal("1.0"), null, null, null, null,
				null, null, false))).doesNotContain("Portfolio");
	}

	@Test
	@DisplayName("tomorrow is stated, so an early warning never reads as history")
	void horizonIsStated() {
		EarningsHit tomorrow = new EarningsHit("US0378331005", "Apple Inc", "AAPL", "tomorrow",
				false, false, new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);

		assertThat(EarningsTextService.forHit(tomorrow)).contains("⏳ Reports tomorrow.");
	}

	@Test
	@DisplayName("an estimated date is labelled as one")
	void estimatedDate() {
		EarningsHit estimated = new EarningsHit("US0378331005", "Apple Inc", "AAPL", "today",
				false, true, new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);

		assertThat(EarningsTextService.forHit(estimated)).contains("Reports today (estimated date).");
	}

	@Test
	@DisplayName("name and currency are HTML-escaped; the card is sent as HTML")
	void escaping() {
		EarningsHit awkward = new EarningsHit("X", "Marks & Spencer <Group>", "MKS", "today",
				false, false, new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);

		assertThat(EarningsTextService.forHit(awkward))
				.startsWith("📅 ❗<b>HOLDING</b> <b>Marks &amp; Spencer</b>");
	}

	@Test
	@DisplayName("no ticker means no monospace part rather than an empty one")
	void noTicker() {
		EarningsHit untickered = new EarningsHit("X", "Some Fund Ltd", null, "today", false, false,
				new BigDecimal("1.0"), null, null, 1, null, null, null, null, true);

		assertThat(EarningsTextService.forHit(untickered))
				.startsWith("📅 ❗<b>HOLDING</b> <b>Some Fund</b>\n");
	}

	@Test
	@DisplayName("the holding mark is on the first line, and only for a name actually held")
	void holdingMark() {
		// First line, not merely present: a notification preview truncates, and the mark is there
		// to be read without opening the card.
		assertThat(EarningsTextService.forHit(hit(false, new BigDecimal("1.0"), null, null, null, null,
				null, null, true))).startsWith("📅 ❗<b>HOLDING</b> ");

		assertThat(EarningsTextService.forHit(hit(false, new BigDecimal("1.0"), null, null, null, null,
				null, null, false))).startsWith("📅 <b>Apple</b>").doesNotContain("HOLDING");
	}

	@Test
	@DisplayName("`held` drives the mark, not the portfolio percentage")
	void holdingMarkIndependentOfPercentage() {
		// A held name the broker prices but has no cost basis for carries a null percentage; it is
		// still held, and the card has to say so.
		String card = EarningsTextService.forHit(hit(false, new BigDecimal("1.0"), null, null, null, null,
				null, null, true));

		assertThat(card).contains("HOLDING").doesNotContain("Portfolio");
	}

	@Test
	@DisplayName("a day with nothing reporting still produces a card, and says what was checked")
	void noneReporting() {
		assertThat(EarningsTextService.forNone("today", 77)).isEqualTo("""
				📅 <b>No earnings today</b>
				77 name(s) checked across your holdings and watchlist.""");

		assertThat(EarningsTextService.forNone("tomorrow", 0)).contains("No earnings tomorrow");
	}

	@Test
	@DisplayName("the morning block names each closed window, holdings marked, figures signed")
	void reactionBlock() {
		String block = EarningsTextService.forReactions(List.of(
				new EarningsReaction("NVIDIA Corp", "NVDA", true, LocalDate.of(2026, 10, 20), 1,
						new BigDecimal("5.66"), null),
				new EarningsReaction("ASML Holding", "ASML.AS", false, LocalDate.of(2026, 10, 14), 5,
						null, "no bar on the window's last day")));

		assertThat(block).isEqualTo("""
				📊 <b>Earnings reactions at the last close</b>
				❗ <b>NVIDIA</b> 1 day <b>+5.7%</b> · reported 20.10.
				• <b>ASML</b> 5 days no bar on the window's last day · reported 14.10.""");
	}
}
