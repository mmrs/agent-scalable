package capital.scalable.agent.market.repository;

import capital.scalable.agent.platform.model.StoredDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;


import capital.scalable.agent.market.entity.EarningsHistoryEntity;

import org.springframework.stereotype.Repository;

/** The stored per-symbol quarters, in MongoDB. */
@Repository
public class MongoEarningsHistoryRepository implements EarningsHistoryRepository {

	private final EarningsHistoryDocumentRepository documents;

	public MongoEarningsHistoryRepository(EarningsHistoryDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<History> read(String symbol) {
		return this.documents.findById(symbol).map(MongoEarningsHistoryRepository::toHistory);
	}

	@Override
	public Map<String, History> byIsin(Collection<String> isins) {
		return this.documents.findByIsinIn(isins).stream()
				.filter(stored -> Objects.nonNull(stored.isin()))
				.map(MongoEarningsHistoryRepository::toHistory)
				.collect(Collectors.toMap(History::isin, history -> history,
						(a, b) -> a.fetchedAt().isAfter(b.fetchedAt()) ? a : b));
	}

	@Override
	public void merge(String symbol, String isin, List<Quarter> quarters, Instant fetchedAt) {
		TreeMap<LocalDate, EarningsHistoryEntity.Quarter> byPeriod =
				new TreeMap<>(Comparator.reverseOrder());
		this.documents.findById(symbol).map(EarningsHistoryEntity::quarters).orElse(List.of())
				.forEach(stored -> byPeriod.put(stored.period(), stored));
		quarters.forEach(quarter -> byPeriod.put(quarter.period(),
				new EarningsHistoryEntity.Quarter(quarter.period(), StoredDecimal.of(quarter.estimate()),
						StoredDecimal.of(quarter.actual()))));
		this.documents.save(new EarningsHistoryEntity(symbol, isin, List.copyOf(byPeriod.values()),
				fetchedAt));
	}

	private static History toHistory(EarningsHistoryEntity stored) {
		List<Quarter> quarters = Objects.isNull(stored.quarters()) ? List.of()
				: stored.quarters().stream()
						.map(quarter -> new Quarter(quarter.period(), StoredDecimal.read(quarter.estimate()),
								StoredDecimal.read(quarter.actual())))
						.sorted(Comparator.comparing(Quarter::period).reversed())
						.toList();
		return new History(stored.symbol(), stored.isin(), quarters, stored.fetchedAt());
	}
}
