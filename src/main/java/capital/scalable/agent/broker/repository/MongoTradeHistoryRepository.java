package capital.scalable.agent.broker.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.bson.types.Decimal128;

import capital.scalable.agent.broker.entity.CachedTradeEntity;
import capital.scalable.agent.broker.model.ObservedTrade;
import capital.scalable.agent.engine.model.Trade;

import org.springframework.stereotype.Repository;

/**
 * Settled transactions in MongoDB, one document each.
 *
 * <p>An adapter over {@link TradeHistoryDocumentRepository}. Writing is a plain save because the
 * document id is the broker's transaction id: the same transaction written twice is one document,
 * which is what a day-scoped delete used to buy when nothing here had a real identity.
 *
 * <p>A retracted transaction therefore lingers rather than vanishing. That is deliberate — its
 * {@code status} and {@code cancelled} travel with it, so the filter can reject it on read, and
 * keeping the row beats deleting the evidence that it existed.
 */
@Repository
public class MongoTradeHistoryRepository implements TradeHistoryRepository {

	private final TradeHistoryDocumentRepository documents;

	public MongoTradeHistoryRepository(TradeHistoryDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public boolean isEmpty() {
		return this.documents.count() == 0;
	}

	@Override
	public List<ObservedTrade> cachedBefore(LocalDateTime cutoff) {
		return this.documents.findByExecutedAtLessThanOrderByExecutedAtAscIdAsc(cutoff).stream()
				.map(MongoTradeHistoryRepository::toObserved)
				.toList();
	}

	@Override
	public List<ObservedTrade> all() {
		return this.documents.findAllByOrderByExecutedAtAscIdAsc().stream()
				.map(MongoTradeHistoryRepository::toObserved)
				.toList();
	}

	@Override
	public void cache(List<ObservedTrade> trades, Instant at) {
		if (trades.isEmpty()) {
			return;
		}
		this.documents.saveAll(trades.stream().map(observed -> toEntity(observed, at)).toList());
	}

	@Override
	public Optional<Instant> oldestWrite() {
		return this.documents.findAll().stream()
				.map(CachedTradeEntity::cachedAt)
				.min(Comparator.naturalOrder());
	}

	@Override
	public void clear() {
		this.documents.deleteAll();
	}

	private static CachedTradeEntity toEntity(ObservedTrade observed, Instant at) {
		Trade trade = observed.trade();
		return new CachedTradeEntity(observed.txId(), observed.at(), trade.isin(), trade.name(),
				trade.kind().name(), observed.status(), observed.cancelled(),
				decimal(trade.quantity()), decimal(trade.amount()), at);
	}

	private static ObservedTrade toObserved(CachedTradeEntity stored) {
		return new ObservedTrade(
				new Trade(stored.executedAt().toLocalDate(), stored.isin(), stored.name(),
						Trade.Kind.valueOf(stored.kind()), big(stored.quantity()),
						big(stored.amount())),
				stored.executedAt(), stored.id(), stored.status(), stored.cancelled());
	}

	private static Decimal128 decimal(BigDecimal value) {
		return Objects.isNull(value) ? null : new Decimal128(value);
	}

	private static BigDecimal big(Decimal128 value) {
		return Objects.isNull(value) ? null : value.bigDecimalValue();
	}
}
