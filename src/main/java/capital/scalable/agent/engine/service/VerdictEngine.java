package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

import capital.scalable.agent.config.VerdictProperties;
import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.Verdict;

import org.springframework.stereotype.Service;

/**
 * The verdict rules. Pure and deterministic: same inputs, same verdicts, no I/O.
 *
 * <pre>
 *   profit ≥ sellProfitPct  → SELL   (unless the gain is below minAbsGain)
 *   loss   ≤ buyDipPct      → BUY
 *   otherwise               → HOLD
 * </pre>
 *
 * <p>The Python engine carries an epsilon here, because a position bought at 100.00 and quoted at
 * 110.00 computes as 9.999999999999998% in IEEE-754 and a threshold of exactly 10% would not
 * fire. {@code BigDecimal} computes that case exactly, so the workaround is deliberately absent
 * rather than translated — see design D8 and {@code VerdictEngineTest}.
 *
 * <p>That holds because the arithmetic deciding a verdict divides by a cost basis and by 100,
 * which have exact decimal forms at the scales the broker quotes. It is not a general property:
 * division with no exact decimal form (a third, say) still rounds at {@code DECIMAL128}, as
 * {@code RealizedLedgerTest} demonstrates. Derived money is therefore compared within a
 * tolerance, never bit-for-bit.
 */
@Service
public class VerdictEngine {

	private static final Comparator<Verdict> MOST_CONSEQUENTIAL_FIRST =
			Comparator.<Verdict, Integer>comparing(verdict -> switch (verdict.action()) {
				case SELL -> 0;
				case BUY -> 1;
				case HOLD -> 2;
			}).thenComparing(VerdictEngine::magnitude, Comparator.reverseOrder());

	/** Judge one holding against the thresholds that apply to it. */
	public Verdict evaluate(Holding holding, VerdictProperties thresholds, boolean muted, String note) {
		BigDecimal profitPercent = holding.unrealizedPercent();
		BigDecimal profitAbsolute = holding.unrealizedAbsolute();
		BigDecimal sellPercent = thresholds.sellProfitPct();
		BigDecimal buyPercent = thresholds.buyDipPct();

		Action action = Action.HOLD;
		BigDecimal distance = null;
		Verdict.Toward toward = Verdict.Toward.NOT_EVALUATED;

		if (profitPercent != null) {
			if (profitPercent.compareTo(sellPercent) >= 0
					&& clearsFloor(profitAbsolute, thresholds.minAbsGain())) {
				action = Action.SELL;
				distance = profitPercent.subtract(sellPercent);
				toward = Verdict.Toward.PAST_SELL_LEVEL;
			}
			else if (profitPercent.compareTo(sellPercent) >= 0) {
				// Past the sell line, blocked only by the floor. Falling through to the branch
				// below computed sellPercent - profitPercent, which is negative once the line is
				// crossed and rendered as "-1.0% gain from a SELL". No percentage distance applies:
				// what holds this back is the money, not the move.
				action = Action.HOLD;
				distance = null;
				toward = Verdict.Toward.BELOW_MIN_GAIN;
			}
			else if (profitPercent.compareTo(buyPercent) <= 0) {
				action = Action.BUY;
				distance = buyPercent.subtract(profitPercent);
				toward = Verdict.Toward.PAST_BUY_LEVEL;
			}
			else {
				BigDecimal toSell = sellPercent.subtract(profitPercent);
				BigDecimal toBuy = profitPercent.subtract(buyPercent);
				boolean sellIsNearer = toSell.compareTo(toBuy) <= 0;
				distance = sellIsNearer ? toSell : toBuy;
				toward = sellIsNearer ? Verdict.Toward.GAIN_FROM_SELL : Verdict.Toward.DROP_FROM_BUY;
			}
		}

		return new Verdict(
				holding.isin(), holding.name(), holding.ticker(), action, muted,
				holding.quantity(), holding.price(), holding.averageCost(), holding.value(),
				profitAbsolute, profitPercent, sellPercent, buyPercent,
				holding.priceAtPercent(sellPercent), holding.priceAtPercent(buyPercent),
				distance, toward, note);
	}

	/** Most consequential first: SELL, then BUY, then HOLD; larger money within each. */
	public List<Verdict> rank(List<Verdict> verdicts) {
		return verdicts.stream().sorted(MOST_CONSEQUENTIAL_FIRST).toList();
	}

	/**
	 * A gain too small to be worth mentioning does not become a SELL.
	 *
	 * <p>An unknown absolute gain clears the floor rather than blocking on it: the percentage
	 * threshold has already been met, and withholding a suggestion because a secondary figure is
	 * missing would be a different rule than the one configured.
	 */
	private static boolean clearsFloor(BigDecimal profitAbsolute, BigDecimal minimum) {
		if (minimum == null || profitAbsolute == null) {
			return true;
		}
		return profitAbsolute.abs().compareTo(minimum) >= 0;
	}

	private static BigDecimal magnitude(Verdict verdict) {
		return verdict.profitLossAbsolute() == null ? BigDecimal.ZERO
				: verdict.profitLossAbsolute().abs();
	}
}
