package capital.scalable.agent.income.repository;

import java.time.LocalDateTime;
import java.util.List;

import capital.scalable.agent.income.entity.CachedIncomeEntity;

import org.springframework.data.domain.Limit;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code income_history} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link IncomeHistoryRepository} rather than injected directly: this bean exists
 * only when a database does, and the agent must start and report without one.
 */
public interface IncomeHistoryDocumentRepository
		extends MongoRepository<CachedIncomeEntity, String> {

	/** By the broker's own clock, then id — one order, so every reader sees one sequence. */
	List<CachedIncomeEntity> findAllByOrderByOccurredAtAscIdAsc();

	/** The reconciliation window as currently cached, for carrying enrichment across a replace. */
	List<CachedIncomeEntity> findByOccurredAtGreaterThanEqual(LocalDateTime from);

	/** How much the window holds — asked as a count, since the answer is only ever compared to zero. */
	long countByOccurredAtGreaterThanEqual(LocalDateTime from);

	/**
	 * The enrichment work list: records of a kind the detail endpoint can add figures to, that
	 * the fetch has not visited yet.
	 *
	 * <p>Filtered by kind rather than taking everything unenriched — a standalone tax booking
	 * carries no {@code tax_details} and never will, so it would fail every time it was asked for.
	 */
	List<CachedIncomeEntity> findByKindInAndEnrichedAtIsNullOrderByOccurredAtAscIdAsc(
			List<String> kinds, Limit limit);
}
