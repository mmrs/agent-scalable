package capital.scalable.agent.income.repository;

import java.util.function.Predicate;
import capital.scalable.agent.platform.model.MassRetraction;
import capital.scalable.agent.platform.model.StoredDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import org.bson.types.Decimal128;

import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.income.entity.CachedIncomeEntity;
import capital.scalable.agent.income.model.IncomeKind;
import capital.scalable.agent.income.model.ObservedIncome;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Repository;

/**
 * Income records in MongoDB, one document each.
 *
 * <p>An adapter over {@link IncomeHistoryDocumentRepository}, shaped like
 * {@code MongoTradeHistoryRepository} because it answers the same questions: the document id is the
 * broker's transaction id, so the same record written twice is one document.
 */
@Slf4j
@Repository
public class MongoIncomeHistoryRepository implements IncomeHistoryRepository {

	private final IncomeHistoryDocumentRepository documents;

	/**
	 * Which stored kinds are income.
	 *
	 * <p>Off the enum, not {@code agent.broker.income-kinds}: that setting says which kinds to ask
	 * the broker for, and a row already stored is income or not regardless of what the next fetch
	 * asks for.
	 */
	private static final List<String> INCOME_KINDS =
			Arrays.stream(IncomeKind.values()).map(Enum::name).toList();

	public MongoIncomeHistoryRepository(IncomeHistoryDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public boolean isEmpty() {
		// By type and kind, not by collection: the store holds trades, and CASH covers cash
		// movements as well as income, so either looser count answers "no" for an empty cache.
		return this.documents.countByTypeAndKindIn(TransactionType.CASH, INCOME_KINDS) == 0;
	}

	@Override
	public List<StoredIncome> all() {
		return this.documents.findByTypeAndKindInOrderByOccurredAtAscIdAsc(
				TransactionType.CASH, INCOME_KINDS).stream()
				.map(MongoIncomeHistoryRepository::toStored)
				.flatMap(Optional::stream)
				.toList();
	}

	@Override
	public long countFrom(LocalDateTime from) {
		return this.documents.countByTypeAndKindInAndOccurredAtGreaterThanEqual(
				TransactionType.CASH, INCOME_KINDS, from);
	}

	@Override
	public void cache(List<ObservedIncome> income, Instant at) {
		if (income.isEmpty()) {
			return;
		}
		// A re-observed record must not lose what a detail fetch already attached: the feed
		// carries no gross, so a plain overwrite would un-enrich the live window on every tick.
		Map<String, CachedIncomeEntity> prior = new HashMap<>();
		this.documents.findByTypeAndKindInAndIdIn(TransactionType.CASH, INCOME_KINDS,
						income.stream().map(ObservedIncome::txId).toList())
				.forEach(entity -> prior.put(entity.id(), entity));
		this.documents.saveAll(income.stream()
				.map(observed -> keepingEnrichment(toEntity(observed, at), prior.get(observed.txId())))
				.toList());
	}

	private static CachedIncomeEntity keepingEnrichment(CachedIncomeEntity fresh,
			CachedIncomeEntity stored) {
		if (Objects.isNull(stored) || Objects.isNull(stored.enrichedAt())) {
			return fresh;
		}
		// A restated amount means the stored gross describes a payment that no longer exists as
		// observed. Dropping the enrichment re-queues one detail read, which beats reporting a
		// withheld figure against the wrong net.
		if (decimalChanged(fresh.amount(), stored.amount())) {
			log.info("Income {} ({}) restated: amount {} -> {}; enrichment dropped for re-fetch.",
					fresh.id(), fresh.name(), stored.amount(), fresh.amount());
			return fresh;
		}
		return fresh.enriched(stored.grossAmount(), stored.taxAmount(), stored.enrichedAt());
	}

	private static boolean decimalChanged(Decimal128 fresh, Decimal128 stored) {
		if (Objects.isNull(fresh) || Objects.isNull(stored)) {
			return !Objects.equals(fresh, stored);
		}
		return fresh.bigDecimalValue().compareTo(stored.bigDecimalValue()) != 0;
	}

	@Override
	public void replaceWindow(LocalDateTime from, List<ObservedIncome> income, Instant at,
			Predicate<String> gone) {
		Map<String, CachedIncomeEntity> prior = new HashMap<>();
		this.documents.findByTypeAndKindInAndOccurredAtGreaterThanEqual(
				TransactionType.CASH, INCOME_KINDS, from)
				.forEach(entity -> prior.put(entity.id(), entity));
		// Upsert first, delete the stale rows after: a report reading concurrently sees the old
		// window, the new one, or briefly their union — never a window-sized hole.
		this.documents.saveAll(income.stream()
				.map(observed -> keepingEnrichment(toEntity(observed, at), prior.get(observed.txId())))
				.toList());
		Set<String> kept = income.stream().map(ObservedIncome::txId).collect(Collectors.toSet());
		List<String> stale = prior.keySet().stream().filter(id -> !kept.contains(id)).toList();
		// The trade path's refusal, for the same reason: a fetch that lost pages looks exactly
		// like the window retracting wholesale, and income is sparse enough that a real
		// retraction is one record.
		if (MassRetraction.isSuspect(stale.size(), prior.size())) {
			log.warn("Window replace kept {} fresh income record(s) but refused to delete {} of "
					+ "{} cached — a truncated fetch is likelier than that many retractions.",
					income.size(), stale.size(), prior.size());
			return;
		}
		List<String> removed = stale.stream().filter(gone).toList();
		this.documents.deleteAllById(removed);
		removed.forEach(id -> log.info("Income {} ({}) no longer in the broker's window; removed.",
				id, prior.get(id).name()));
	}

	@Override
	public List<String> unenriched(int limit) {
		if (limit <= 0) {
			return List.of();
		}
		return this.documents.findByTypeAndKindInAndEnrichedAtIsNullOrderByOccurredAtAscIdAsc(
				TransactionType.CASH, 
						IncomeKind.withholdingKinds(), Limit.of(limit))
				.stream()
				.map(CachedIncomeEntity::id)
				.toList();
	}

	@Override
	public void enrich(String id, Figures figures) {
		// Filtered, not findById. A SECURITY document sitting at this id — "?" is written by every
		// extractor for a row the feed gave no id — maps into CachedIncomeEntity and throws out of
		// the sync tick from the compact constructor.
		this.documents.findByTypeAndKindInAndIdIn(TransactionType.CASH, INCOME_KINDS, List.of(id))
				.forEach(stored -> this.documents.save(stored.enriched(
						StoredDecimal.of(figures.grossAmount()), StoredDecimal.of(figures.taxAmount()),
						figures.at())));
	}

	private static CachedIncomeEntity toEntity(ObservedIncome observed, Instant at) {
		return new CachedIncomeEntity(observed.txId(), observed.at(), TransactionType.CASH,
				observed.kind().name(), observed.status(), observed.relatedIsin(), observed.name(),
				observed.currency(), StoredDecimal.of(observed.amount()), at, null, null, null);
	}

	/**
	 * The stored document as an observation, or empty when its kind is one this agent no longer
	 * counts as income — a row left by an older allow-list is skipped rather than renamed.
	 */
	private static Optional<StoredIncome> toStored(CachedIncomeEntity entity) {
		return IncomeKind.of(entity.kind()).map(kind -> new StoredIncome(
				new ObservedIncome(entity.id(), entity.occurredAt(), kind, entity.status(),
						entity.relatedIsin(), entity.name(), entity.currency(),
						StoredDecimal.read(entity.amount())),
				StoredDecimal.read(entity.grossAmount()), StoredDecimal.read(entity.taxAmount()), entity.enrichedAt()));
	}
}
