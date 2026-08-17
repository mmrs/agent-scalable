package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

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
 * <p>The Python engine's epsilon is deliberately absent, not lost: it existed because 100.00 → 110.00
 * is 9.999999999999998% in IEEE-754 so an exact 10% threshold would not fire, and {@code BigDecimal}
 * gets that right. Only that case — derived money still rounds at {@code DECIMAL128} and needs tolerance.
 */
@Service
public class VerdictEngineService {

	private static final Comparator<Verdict> MOST_CONSEQUENTIAL_FIRST =
			Comparator.<Verdict, Integer>comparing(verdict -> switch (verdict.action()) {
				case SELL -> 0;
				case BUY -> 1;
				case HOLD -> 2;
			}).thenComparing(VerdictEngineService::magnitude, Comparator.reverseOrder());

	/** Judge one holding against the thresholds that apply to it. */
	public Verdict evaluate(Holding holding, VerdictProperties thresholds, boolean muted, String note) {
		BigDecimal profitPercent = holding.unrealizedPercent();
		BigDecimal profitAbsolute = holding.unrealizedAbsolute();
		BigDecimal sellPercent = thresholds.sellProfitPct();
		BigDecimal buyPercent = thresholds.buyDipPct();

		Action action = Action.HOLD;
		BigDecimal distance = null;
		Verdict.Toward toward = Verdict.Toward.NOT_EVALUATED;

		if (Objects.nonNull(profitPercent)) {
			if (profitPercent.compareTo(sellPercent) >= 0
					&& clearsFloor(profitAbsolute, thresholds.minAbsGain())) {
				action = Action.SELL;
				distance = profitPercent.subtract(sellPercent);
				toward = Verdict.Toward.PAST_SELL_LEVEL;
			}
			else if (profitPercent.compareTo(sellPercent) >= 0) {
				// Past the sell line, blocked only by the floor. Falling through to the branch below
				// computed sellPercent - profitPercent, which is negative once the line is crossed and
				// rendered as "-1.0% gain from a SELL". What holds this back is the money, not the move.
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
		if (Objects.isNull(minimum) || Objects.isNull(profitAbsolute)) {
			return true;
		}
		return profitAbsolute.abs().compareTo(minimum) >= 0;
	}

	private static BigDecimal magnitude(Verdict verdict) {
		return Objects.isNull(verdict.profitLossAbsolute()) ? BigDecimal.ZERO
				: verdict.profitLossAbsolute().abs();
	}
}
