package capital.scalable.agent.market.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import capital.scalable.agent.market.entity.EarningsCalendarEntity;

import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.mongodb.repository.Query;

/**
 * The {@code earnings_calendar} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link EarningsCalendarRepository} rather than injected directly — the port
 * is what the rest of the application depends on.
 *
 * <p>The range queries are written out rather than derived, for two reasons that both bite
 * silently. Derived {@code Between} is <em>exclusive</em>, so a horizon read would have dropped
 * anything dated exactly on today or on the horizon's last day — the two dates most likely to matter.
 *
 * <p>And a derived name cannot put two conditions on one field: Spring Data refuses
 * {@code DateGreaterThanAndDateNotIn} outright rather than composing it.
 */
public interface EarningsCalendarDocumentRepository
		extends MongoRepository<EarningsCalendarEntity, String> {

	/** Both ends inclusive, unlike a derived {@code Between}. */
	@Query(value = "{ 'date': { $gte: ?0, $lte: ?1 } }", sort = "{ 'date': 1 }")
	List<EarningsCalendarEntity> findInRange(LocalDate from, LocalDate to);

	/**
	 * By ISIN, not by symbol: a corrected market-data symbol must not orphan the dates already
	 * accumulated under the old one, and the instrument is the thing that reported.
	 */
	Optional<EarningsCalendarEntity> findFirstByIsinAndDateLessThanEqualOrderByDateDesc(
			String isin, LocalDate day);

	/**
	 * The mirror of the above: the soonest report not yet behind us.
	 *
	 * <p>On or after the day asked about, <em>not</em> strictly after. A reminder led by zero days
	 * is owed on the reporting date itself, and excluding that date made it unresolvable from the
	 * moment it arrived — such a reminder was never owed at all, silently, every quarter.
	 *
	 * <p>A report already spoken for is filtered by the caller's own record of it, not here.
	 */
	Optional<EarningsCalendarEntity> findFirstByIsinAndDateGreaterThanEqualOrderByDateAsc(
			String isin, LocalDate day);

	/** Any row carrying this symbol, so a caller's ticker can be resolved to the instrument. */
	Optional<EarningsCalendarEntity> findFirstBySymbol(String symbol);

	Optional<EarningsCalendarEntity> findFirstByOrderByDateAsc();

	Optional<EarningsCalendarEntity> findFirstByOrderByDateDesc();

	/** One symbol's unconfirmed dates from a day onwards, except those named. */
	@Query(value = "{ 'symbol': ?0, 'date': { $gte: ?1, $nin: ?2 }, 'epsActual': null }",
			delete = true)
	void deleteUnconfirmedFrom(String symbol, LocalDate from, Collection<LocalDate> keep);

	/** The same without an exception list, since an empty {@code $nin} is easy to get wrong. */
	@Query(value = "{ 'symbol': ?0, 'date': { $gte: ?1 }, 'epsActual': null }", delete = true)
	void deleteUnconfirmedFrom(String symbol, LocalDate from);

	/** One symbol's unconfirmed entries on exactly the dates named. */
	@Query(value = "{ 'symbol': ?0, 'date': { $in: ?1 }, 'epsActual': null }", delete = true)
	void deleteUnconfirmedOn(String symbol, Collection<LocalDate> dates);

	/** Unconfirmed future dates belonging to symbols nobody follows any more. */
	@Query(value = "{ 'symbol': { $nin: ?1 }, 'isin': { $nin: ?2 }, 'date': { $gt: ?0 }, 'epsActual': null }",
			delete = true)
	void deleteUnfollowedFutures(LocalDate after, Collection<String> followed, Collection<String> keptIsins);
}
