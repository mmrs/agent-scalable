package capital.scalable.agent.engine.service;

import java.math.BigDecimal;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.model.Decimals;
import capital.scalable.agent.engine.model.Run;
import capital.scalable.agent.engine.model.RunEvidence;
import capital.scalable.agent.engine.model.WatchItem;

import org.springframework.stereotype.Service;

/**
 * Watchlist names whose price has moved past their band since the anchor.
 *
 * <p>One anchor per name — a price, moved to the current price every time the name fires. The
 * next move is therefore always measured from the last thing this name said, not from a fixed
 * starting point, so a steadily climbing instrument reports at intervals instead of once.
 *
 * <p>The band is a ladder: consecutive same-direction moves face progressively tighter gates,
 * decided by {@link RealertLadderService} — the same component the verdict gates use.
 *
 * <p>The band is configured in percent while the anchor and price are money, so each evaluation
 * scales the percent rungs against the anchor and lets the ladder work in price space; the run's
 * origin and extreme are then prices, which is what the retrace must measure against.
 *
 * <p>Silent on first sighting, unlike {@link RealertGateService}, which emits. A first price here has
 * crossed nothing: there is no cost basis to be up or down against, so the first observation only
 * establishes where to measure from.
 */
@Service
public class WatchBandService {

	private static final BigDecimal HUNDRED = new BigDecimal("100");

	private final RealertLadderService ladder;

	public WatchBandService(RealertLadderService ladder) {
		this.ladder = ladder;
	}

	/**
	 * One watchlist name that moved past its band.
	 *
	 * @param anchor the price this name last had something to say at
	 * @param movePercent change from {@code anchor} to {@code price} — both the headline reading
	 *     and exactly what the gate tested
	 * @param thresholdPercent the rung's gate, in percent of the anchor
	 */
	public record Move(
			String isin,
			String name,
			String ticker,
			BigDecimal price,
			BigDecimal anchor,
			BigDecimal movePercent,
			BigDecimal thresholdPercent,
			String currency,
			RunEvidence evidence) {

		/** Without evidence — a sample or a test, where no streak exists. */
		public Move(String isin, String name, String ticker, BigDecimal price, BigDecimal anchor,
				BigDecimal movePercent, BigDecimal thresholdPercent, String currency) {
			this(isin, name, ticker, price, anchor, movePercent, thresholdPercent, currency, null);
		}
	}

	/** The ladder a name must climb, in percent of the anchor, and the retrace that ends runs. */
	public record Band(List<BigDecimal> upPercent, List<BigDecimal> downPercent,
			BigDecimal retracePct) {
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
			// Distinct from any verdict's key, so a held-and-watched name keeps separate memories.
			AlertKey key = AlertKey.watchAnchor(item.isin());
			Band band = bandFor.apply(item.isin());
			if (Objects.isNull(band)) {
				// Muted is lost standing (design D3): the streak ends, the anchor stays.
				state.recordRun(key, null);
				continue;
			}
			if (item.staleQuote() || !positive(item.price())) {
				continue;   // a quote blip, not lost standing — the run rides it out
			}
			BigDecimal anchor = state.last(key).orElse(null);
			if (Objects.isNull(anchor) || !positive(anchor)) {
				state.record(key, item.price());   // first sighting — silent, and no streak
				continue;
			}
			if (seeding) {
				continue;
			}

			RealertLadderService.Decision decision = this.ladder.decide(
					state.run(key).orElse(null), anchor, item.price(), scaled(band, anchor));
			state.recordRun(key, decision.run());
			if (!decision.fire()) {
				continue;
			}

			BigDecimal move = item.price().subtract(anchor)
					.divide(anchor, Decimals.MATH)
					.multiply(HUNDRED);
			// Direction and rung come from the decision that fired — re-deriving either from
			// the move here is the divergence design D4 exists to prevent.
			List<BigDecimal> rungs = decision.run().direction() == Run.Direction.UP
					? band.upPercent() : band.downPercent();
			BigDecimal gate = rungs.get(decision.rung());
			moves.add(new Move(item.isin(), item.name(), item.ticker(), item.price(),
					anchor, move, gate, item.currency(),
					new RunEvidence(decision.run().direction(), decision.run().length(),
							decision.rung(), gate)));
			state.record(key, item.price());   // the anchor moves to the alerting price
		}

		return new Outcome(List.copyOf(moves), state);
	}

	/** The percent rungs as price distances from this anchor, so the ladder works in money. */
	private RealertLadderService.Ladders scaled(Band band, BigDecimal anchor) {
		return new RealertLadderService.Ladders(scaledView(band.upPercent(), anchor),
				scaledView(band.downPercent(), anchor), band.retracePct());
	}

	/**
	 * A view that scales a rung the moment it is read. The ladder reads one rung per
	 * evaluation, so eagerly scaling both full ladders for every name every cycle multiplied
	 * work by the ladder depth for values that were immediately discarded.
	 */
	private static List<BigDecimal> scaledView(List<BigDecimal> percents, BigDecimal anchor) {
		return new AbstractList<>() {
			@Override
			public BigDecimal get(int index) {
				return price(anchor, percents.get(index));
			}

			@Override
			public int size() {
				return percents.size();
			}
		};
	}

	private static BigDecimal price(BigDecimal anchor, BigDecimal percent) {
		return anchor.multiply(percent).divide(HUNDRED, Decimals.MATH);
	}

	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.compareTo(BigDecimal.ZERO) > 0;
	}
}
