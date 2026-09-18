package capital.scalable.agent.income.repository;

import java.time.LocalDateTime;
import java.util.List;

import capital.scalable.agent.broker.entity.TransactionType;
import capital.scalable.agent.income.entity.CachedIncomeEntity;

import org.springframework.data.domain.Limit;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The income rows of {@code broker_transactions}, as Spring Data exposes it.
 *
 * <p>Every method carries {@code Type} <em>and</em> {@code KindIn}. Type alone is not enough: the
 * broker calls income and cash movements alike a {@code CASH_TRANSACTION}, so a type-only query
 * counts deposits as income.
 *
 * <p>That is not hypothetical — an unfiltered {@code count()} here answered "is the income cache
 * empty?", and either mistake answers no for a cache holding no income at all.
 *
 * <p>Reached through {@link IncomeHistoryRepository} rather than injected directly: this bean exists
 * only when a database does, and the agent must start and report without one.
 */
public interface IncomeHistoryDocumentRepository
		extends MongoRepository<CachedIncomeEntity, String> {

	/** By the broker's own clock, then id — one order, so every reader sees one sequence. */
	List<CachedIncomeEntity> findByTypeAndKindInOrderByOccurredAtAscIdAsc(
			TransactionType type, List<String> kinds);

	/** The reconciliation window as currently cached, for carrying enrichment across a replace. */
	List<CachedIncomeEntity> findByTypeAndKindInAndOccurredAtGreaterThanEqual(
			TransactionType type, List<String> kinds, LocalDateTime from);

	/** How much the window holds — asked as a count, since the answer is only ever compared to zero. */
	long countByTypeAndKindInAndOccurredAtGreaterThanEqual(
			TransactionType type, List<String> kinds, LocalDateTime from);

	/**
	 * The enrichment already held for these ids, filtered by type and kind.
	 *
	 * <p>Not the inherited {@code findAllById}: the collection holds trades and cash movements
	 * too, and either mapped into a {@link CachedIncomeEntity} throws or carries the wrong shape.
	 */
	List<CachedIncomeEntity> findByTypeAndKindInAndIdIn(
			TransactionType type, List<String> kinds, List<String> ids);

	/** How many income rows are cached at all — the empty check the cold path gates on. */
	long countByTypeAndKindIn(TransactionType type, List<String> kinds);

	/**
	 * The enrichment work list: records of a kind the detail endpoint can add figures to, that
	 * the fetch has not visited yet.
	 *
	 * <p>Filtered by kind rather than taking everything unenriched — a standalone tax booking
	 * carries no {@code tax_details} and never will, so it would fail every time it was asked for.
	 */
	List<CachedIncomeEntity> findByTypeAndKindInAndEnrichedAtIsNullOrderByOccurredAtAscIdAsc(
			TransactionType type, List<String> kinds, Limit limit);
}
