package capital.scalable.agent.cash.repository;

import java.time.LocalDateTime;
import java.util.List;

import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.cash.entity.CachedCashFlowEntity;

import org.springframework.data.domain.Range;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The cash rows of {@code broker_transactions}, as Spring Data exposes it.
 *
 * <p>Every method carries both a {@code Type} and a {@code KindIn} predicate. Type alone is not
 * enough here, unlike for trades: income shares {@code CASH}, so a type-only query would sum
 * dividends into a figure that means money the user sent.
 */
public interface CashFlowDocumentRepository
		extends MongoRepository<CachedCashFlowEntity, String> {

	/** Everything cached of these kinds, oldest first. */
	List<CachedCashFlowEntity> findByTypeAndKindInOrderByOccurredAtAscIdAsc(
			TransactionType type, List<String> kinds);

	/**
	 * The same, bounded — both ends inclusive, which is what a calendar period means.
	 *
	 * <p>Takes a {@link Range} rather than two plain bounds. {@code Between} over two arguments
	 * renders {@code $gt}/{@code $lt} — exclusive at both ends — and a {@code Range} is the form
	 * that carries whether each bound is inclusive.
	 *
	 * <p>Not a nicety: cash is stamped at midnight of its event date, so a movement on the period's
	 * first day sits exactly on the lower bound, and the exclusive form dropped it. A month's total
	 * was silently missing whatever happened on the 1st.
	 */
	List<CachedCashFlowEntity> findByTypeAndKindInAndOccurredAtBetweenOrderByOccurredAtAscIdAsc(
			TransactionType type, List<String> kinds, Range<LocalDateTime> occurredAt);

	/** The window as currently cached, for carrying a replace across it. */
	List<CachedCashFlowEntity> findByTypeAndKindInAndOccurredAtGreaterThanEqual(
			TransactionType type, List<String> kinds, LocalDateTime from);

	/** How many cash rows are held — the empty check the backfill gates on. */
	long countByTypeAndKindIn(TransactionType type, List<String> kinds);
}
