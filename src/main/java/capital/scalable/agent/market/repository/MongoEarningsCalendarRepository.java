package capital.scalable.agent.market.repository;

import capital.scalable.agent.platform.model.StoredDecimal;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;


import capital.scalable.agent.market.entity.EarningsCalendarEntity;
import capital.scalable.agent.market.entity.EarningsRefreshEntity;
import capital.scalable.agent.market.model.ReportTime;

import org.springframework.stereotype.Repository;

/**
 * The stored earnings calendar, in MongoDB.
 *
 * <p>Owns the translation between the wire type the documents hold and the {@code BigDecimal} the
 * domain works in, the way {@code AlertStateEntity}'s adapter does.
 */
@Repository
public class MongoEarningsCalendarRepository implements EarningsCalendarRepository {

	private final EarningsCalendarDocumentRepository entries;

	private final EarningsRefreshDocumentRepository refreshes;

	public MongoEarningsCalendarRepository(EarningsCalendarDocumentRepository entries,
			EarningsRefreshDocumentRepository refreshes) {
		this.entries = entries;
		this.refreshes = refreshes;
	}

	@Override
	public void upsert(Collection<Entry> batch) {
		if (batch.isEmpty()) {
			return;
		}
		// saveAll on a document whose id already exists is a replace, which is what makes a
		// pending entry become reported in place rather than arriving alongside itself.
		this.entries.saveAll(batch.stream().map(MongoEarningsCalendarRepository::toEntity).toList());
	}

	@Override
	public List<Entry> inRange(LocalDate from, LocalDate to) {
		return this.entries.findInRange(from, to).stream()
				.map(MongoEarningsCalendarRepository::toEntry)
				.toList();
	}

	@Override
	public Optional<Entry> latestOnOrBefore(String isin, LocalDate day) {
		return this.entries.findFirstByIsinAndDateLessThanEqualOrderByDateDesc(isin, day)
				.map(MongoEarningsCalendarRepository::toEntry);
	}

	@Override
	public Optional<Entry> earliestAfter(String isin, LocalDate day) {
		return this.entries.findFirstByIsinAndDateGreaterThanEqualOrderByDateAsc(isin, day)
				.map(MongoEarningsCalendarRepository::toEntry);
	}

	@Override
	public Optional<String> isinForSymbol(String symbol) {
		return this.entries.findFirstBySymbol(symbol).map(EarningsCalendarEntity::isin);
	}

	@Override
	public Optional<LocalDate> earliestDateHeld() {
		return this.entries.findFirstByOrderByDateAsc().map(EarningsCalendarEntity::date);
	}

	@Override
	public Optional<LocalDate> latestDateHeld() {
		return this.entries.findFirstByOrderByDateDesc().map(EarningsCalendarEntity::date);
	}

	@Override
	public List<String> symbolsDatedIn(LocalDate from, LocalDate to) {
		return this.entries.findInRange(from, to).stream()
				.map(EarningsCalendarEntity::symbol)
				.distinct()
				.toList();
	}

	@Override
	public void removeUnconfirmedFrom(String symbol, LocalDate from, Collection<LocalDate> keep) {
		// An empty keep-set means the provider returned no date for this symbol at all, which is a
		// cancellation rather than a reason to skip. The explicit form says that without depending
		// on how an empty `$nin` behaves.
		if (keep.isEmpty()) {
			this.entries.deleteUnconfirmedFrom(symbol, from);
			return;
		}
		this.entries.deleteUnconfirmedFrom(symbol, from, keep);
	}

	@Override
	public void removeUnconfirmedOn(String symbol, Collection<LocalDate> dates) {
		if (dates.isEmpty()) {
			return;
		}
		this.entries.deleteUnconfirmedOn(symbol, dates);
	}

	@Override
	public void removeUnfollowedFutures(LocalDate after, Collection<String> followed,
			Collection<String> keptIsins) {
		if (followed.isEmpty()) {
			// Nothing is followed, which a sweep never reports. Deleting the whole forward
			// calendar on that reading would be the worst possible response to a bad snapshot.
			return;
		}
		this.entries.deleteUnfollowedFutures(after, followed, keptIsins);
	}

	@Override
	public Optional<Refresh> readRefresh() {
		return this.refreshes.findById(EarningsRefreshEntity.CURRENT)
				.filter(stored -> Objects.nonNull(stored.completedAt()))
				.map(stored -> new Refresh(stored.completedAt(), stored.symbolsSwept(),
						stored.symbolsFailed(), safe(stored.failedSymbols()),
						safe(stored.sweptSymbols()), stored.coveredTo(),
						safe(stored.neverReport()), stored.heldSymbols(),
						safe(stored.unreachableSymbols())));
	}

	@Override
	public void writeRefresh(Refresh refresh) {
		// Guarded like the read: the record carries several lists now, and a null in any of them
		// would throw here — at the very end of a ~90s sweep, losing the whole pass.
		this.refreshes.save(EarningsRefreshEntity.current(refresh.completedAt(),
				refresh.symbolsSwept(), safe(refresh.failedSymbols()), safe(refresh.sweptSymbols()),
				refresh.coveredTo(), safe(refresh.neverReport()), refresh.heldSymbols(),
				safe(refresh.unreachableSymbols())));
	}

	private static EarningsCalendarEntity toEntity(Entry entry) {
		return EarningsCalendarEntity.of(entry.symbol(), entry.isin(), entry.name(), entry.date(),
				StoredDecimal.of(entry.epsEstimate()), StoredDecimal.of(entry.epsActual()), entry.time().name(),
				entry.epsCurrency(), entry.fetchedAt());
	}

	private static Entry toEntry(EarningsCalendarEntity stored) {
		return new Entry(stored.symbol(), stored.isin(), stored.name(), stored.date(),
				StoredDecimal.read(stored.epsEstimate()), StoredDecimal.read(stored.epsActual()),
				ReportTime.fromStored(stored.reportTime()), stored.epsCurrency(), stored.fetchedAt());
	}

	/** A document written before this field existed reads as empty, not as null downstream. */
	private static List<String> safe(List<String> stored) {
		return Objects.isNull(stored) ? List.of() : List.copyOf(stored);
	}
}
