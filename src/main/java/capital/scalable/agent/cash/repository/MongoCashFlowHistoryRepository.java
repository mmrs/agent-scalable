package capital.scalable.agent.cash.repository;

import java.util.function.Predicate;
import capital.scalable.agent.platform.model.MassRetraction;
import capital.scalable.agent.platform.model.StoredDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.cash.entity.CachedCashFlowEntity;
import capital.scalable.agent.cash.model.CashFlowKind;
import capital.scalable.agent.cash.model.ObservedCashFlow;

import org.springframework.data.domain.Range;
import org.springframework.stereotype.Repository;

/**
 * Cash movements in MongoDB, sharing {@code broker_transactions} with trades and income.
 *
 * <p>Every read carries the kind list as well as the type, because income is a {@code CASH}
 * transaction too and a deposit is not a dividend.
 */
@Slf4j
@Repository
public class MongoCashFlowHistoryRepository implements CashFlowHistoryRepository {

	/**
	 * Which stored kinds this repository writes and replaces, fees included.
	 *
	 * <p>Off the enum, not {@code agent.broker.cash-kinds}: that setting says which kinds to ask
	 * the broker for, and a stored row is a movement or not regardless of the next fetch.
	 */
	private static final List<String> CASH_KINDS =
			Arrays.stream(CashFlowKind.values()).map(Enum::name).toList();

	/** Which of them every movement read asks for. */
	private static final List<String> MOVEMENT_KINDS = CashFlowKind.movementKinds();

	private final CashFlowDocumentRepository documents;

	public MongoCashFlowHistoryRepository(CashFlowDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public boolean isEmpty() {
		return this.documents.countByTypeAndKindIn(TransactionType.CASH, MOVEMENT_KINDS) == 0;
	}

	@Override
	public List<ObservedCashFlow> all() {
		return ofKinds(MOVEMENT_KINDS);
	}

	@Override
	public List<ObservedCashFlow> fees() {
		return ofKinds(List.of(CashFlowKind.FEE.name()));
	}

	private List<ObservedCashFlow> ofKinds(List<String> kinds) {
		return this.documents
				.findByTypeAndKindInOrderByOccurredAtAscIdAsc(TransactionType.CASH, kinds)
				.stream()
				.map(MongoCashFlowHistoryRepository::toObserved)
				.flatMap(Optional::stream)
				.toList();
	}

	@Override
	public List<ObservedCashFlow> between(LocalDateTime from, LocalDateTime to) {
		return this.documents
				.findByTypeAndKindInAndOccurredAtBetweenOrderByOccurredAtAscIdAsc(
						TransactionType.CASH, MOVEMENT_KINDS, Range.closed(from, to))
				.stream()
				.map(MongoCashFlowHistoryRepository::toObserved)
				.flatMap(Optional::stream)
				.toList();
	}

	@Override
	public Optional<LocalDateTime> earliest() {
		// The first of the ordered read rather than a separate query: the list is already sorted
		// and this is asked once per report, not per row.
		return all().stream().map(ObservedCashFlow::at).findFirst();
	}

	@Override
	public void cache(List<ObservedCashFlow> movements, Instant at) {
		this.documents.saveAll(movements.stream()
				.map(movement -> toEntity(movement, at))
				.toList());
	}

	@Override
	public void replaceWindow(LocalDateTime from, List<ObservedCashFlow> movements, Instant at,
			Predicate<String> gone) {
		List<CachedCashFlowEntity> prior = this.documents
				.findByTypeAndKindInAndOccurredAtGreaterThanEqual(
						TransactionType.CASH, CASH_KINDS, from);
		// The guard the trades and the income have: one cached movement passes the half rule below,
		// so an answer that lost its pages would delete it.
		if (movements.isEmpty() && !prior.isEmpty()) {
			log.warn("Cash window replace refused: the broker returned no movements for a window "
					+ "the cache holds {} of; keeping them and retrying next pass.", prior.size());
			return;
		}
		// Upsert first, delete the stale rows after: a report reading concurrently sees the old
		// window, the new one, or briefly their union — never a window-sized hole.
		cache(movements, at);

		Set<String> kept = movements.stream()
				.map(ObservedCashFlow::txId).collect(Collectors.toSet());
		List<String> stale = prior.stream()
				.map(CachedCashFlowEntity::id)
				.filter(id -> !kept.contains(id))
				.toList();
		// The refusal the other two paths have, for their reason: a fetch that lost pages looks
		// exactly like the window retracting wholesale, and cash is sparse enough that a real
		// retraction is one movement.
		if (MassRetraction.isSuspect(stale.size(), prior.size())) {
			log.warn("Cash window replace kept {} fresh movement(s) but refused to delete {} of "
					+ "{} cached — a truncated fetch is likelier than that many retractions.",
					movements.size(), stale.size(), prior.size());
			return;
		}
		List<String> removed = stale.stream().filter(gone).toList();
		this.documents.deleteAllById(removed);
		removed.forEach(id -> log.info("Cash movement {} no longer in the broker's window; removed.",
				id));
	}

	private static CachedCashFlowEntity toEntity(ObservedCashFlow observed, Instant at) {
		return new CachedCashFlowEntity(observed.txId(), observed.at(), TransactionType.CASH,
				observed.kind().name(), observed.status(), observed.description(),
				observed.currency(), StoredDecimal.of(observed.amount()), at);
	}

	/**
	 * The stored document as an observation, or empty when its kind is one this agent no longer
	 * counts — a row left by an older allow-list is skipped rather than renamed.
	 */
	private static Optional<ObservedCashFlow> toObserved(CachedCashFlowEntity entity) {
		return CashFlowKind.of(entity.kind()).map(kind -> new ObservedCashFlow(
				entity.id(), entity.occurredAt(), kind, entity.status(), entity.name(),
				entity.currency(), StoredDecimal.read(entity.amount())));
	}
}
