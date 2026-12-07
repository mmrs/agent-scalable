package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.portfolio.entity.PositionEntity;
import capital.scalable.agent.portfolio.repository.PositionRepository;

import org.bson.types.Decimal128;
import org.springframework.stereotype.Service;

/**
 * Keeps the holdings a monitor cycle already read: no broker call.
 *
 * <p>Pages and reports that must stay off the broker read these rows instead, so a position's
 * cost and value are the broker's own figures as of the last cycle.
 */
@Service
public class PositionCaptureService {

	private final PositionRepository repository;

	public PositionCaptureService(PositionRepository repository) {
		this.repository = repository;
	}

	/**
	 * Replaces the stored positions with the cycle's. A read that reported issues only adds and
	 * updates: a holding missing from a faulty read is not evidence the position was closed.
	 */
	public void capture(List<Holding> holdings, boolean complete, Instant at) {
		Set<String> held = new HashSet<>();
		for (Holding holding : holdings) {
			held.add(holding.isin());
			this.repository.save(new PositionEntity(holding.isin(), holding.name(), holding.ticker(),
					decimal(holding.quantity()), decimal(holding.price()), decimal(holding.averageCost()),
					decimal(holding.reportedValue()), decimal(holding.previousClose()), holding.currency(),
					holding.staleQuote(), at));
		}
		if (complete) {
			this.repository.deleteAllById(this.repository.findAll().stream().map(PositionEntity::isin)
					.filter(isin -> !held.contains(isin)).toList());
		}
	}

	/** The stored position as the engine's own type, so its P/L methods answer. */
	public static Holding holdingOf(PositionEntity stored) {
		return new Holding(stored.isin(), stored.name(), stored.ticker(), big(stored.quantity()),
				big(stored.price()), big(stored.averageCost()), stored.currency(), big(stored.previousClose()),
				big(stored.reportedValue()), stored.staleQuote());
	}

	private static Decimal128 decimal(BigDecimal value) {
		return Objects.isNull(value) ? null : new Decimal128(value);
	}

	private static BigDecimal big(Decimal128 value) {
		return Objects.isNull(value) ? null : value.bigDecimalValue();
	}
}
