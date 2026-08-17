package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.WatchItem;

import org.springframework.stereotype.Service;

/**
 * Watchlist names whose price has moved past their band since the anchor.
 *
 * <p>One anchor per name — a price, moved to the current price every time the name fires. The
 * next move is therefore always measured from the last thing this name said, not from a fixed
 * starting point, so a steadily climbing instrument reports at intervals instead of once.
 *
 * <p>Silent on first sighting, unlike {@link RealertGateService}, which emits. A first price here has
 * crossed nothing: there is no cost basis to be up or down against, so the first observation only
 * establishes where to measure from.
 */
@Service
public class WatchBandService {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	/**
	 * One watchlist name that moved past its band.
	 *
	 * @param anchor the price this name last had something to say at
	 * @param movePercent change from {@code anchor} to {@code price} — both the headline reading
	 *     and exactly what the gate tested
	 */
	public record Move(
			String isin,
			String name,
			String ticker,
			BigDecimal price,
			BigDecimal anchor,
			BigDecimal movePercent,
			BigDecimal thresholdPercent,
			String currency) {
	}

	/** The band a name must cross, in percent, in each direction. */
	public record Band(BigDecimal upPercent, BigDecimal downPercent) {
	}

	public record Outcome(List<Move> moves, AlertState state) {
	}

	/**
	 * @param bandFor the band applying to a given instrument, or null when it is muted
	 * @param seed when true, establish anchors without reporting any move
	 */
	public Outcome evaluate(List<WatchItem> watchlist, AlertState state,
			Function<String, Band> bandFor, Boolean seed) {
		boolean seeding = (Objects.isNull(seed)) ? state.isFresh() : seed;
		List<Move> moves = new ArrayList<>();

		for (WatchItem item : watchlist) {
			Band band = bandFor.apply(item.isin());
			if (Objects.isNull(band) || item.staleQuote() || !positive(item.price())) {
				continue;
			}
			// Distinct from any verdict's key, so a held-and-watched name keeps separate memories.
			AlertKey key = AlertKey.watchAnchor(item.isin());
			BigDecimal anchor = state.last(key).orElse(null);
			if (Objects.isNull(anchor) || !positive(anchor)) {
				state.record(key, item.price());   // first sighting — silent
				continue;
			}
			if (seeding) {
				continue;
			}

			BigDecimal move = item.price().subtract(anchor)
					.divide(anchor, Decimals.MATH)
					.multiply(HUNDRED);
			boolean up = move.compareTo(BigDecimal.ZERO) >= 0;
			BigDecimal gate = up ? band.upPercent() : band.downPercent();
			if (move.abs().compareTo(gate.abs()) < 0) {
				continue;
			}

			moves.add(new Move(item.isin(), item.name(), item.ticker(), item.price(),
					anchor, move, gate, item.currency()));
			state.record(key, item.price());   // the anchor moves to the alerting price
		}

		return new Outcome(List.copyOf(moves), state);
	}

	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.compareTo(BigDecimal.ZERO) > 0;
	}
}
