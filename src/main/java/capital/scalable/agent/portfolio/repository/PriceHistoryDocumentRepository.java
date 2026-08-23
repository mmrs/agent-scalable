package capital.scalable.agent.portfolio.repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.portfolio.entity.PriceHistoryEntity;

import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code price_history} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link PriceHistoryRepository} rather than injected directly, for the reason
 * {@code TradeHistoryDocumentRepository} gives: this bean exists only when a database does.
 *
 * <p>Only single-bound queries are derived here. Two derived conditions on one field build two
 * separate {@code date} expressions, which the driver rejects, and {@code Between} would exclude
 * the boundary days — losing the very day a window measures from.
 *
 * <p>Closed ranges are built as one criteria chain in {@link MongoPriceHistoryRepository} instead.
 */
public interface PriceHistoryDocumentRepository
		extends MongoRepository<PriceHistoryEntity, String> {

	Optional<PriceHistoryEntity> findFirstByIsinAndDateLessThanOrderByDateDesc(
			String isin, LocalDate exclusiveEnd);

	Optional<PriceHistoryEntity> findFirstByIsinAndDateLessThanEqualOrderByDateDesc(
			String isin, LocalDate target);

	Optional<PriceHistoryEntity> findFirstByIsinOrderByDateAsc(String isin);

	List<PriceHistoryEntity> findByIsinInAndDate(List<String> isins, LocalDate date);
}
