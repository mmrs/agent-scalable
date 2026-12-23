package capital.scalable.agent.portfolio.repository;

import capital.scalable.agent.platform.model.StoredDecimal;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.bson.types.Decimal128;

import capital.scalable.agent.portfolio.entity.PriceHistoryEntity;
import capital.scalable.agent.portfolio.model.PriceAnomaly;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.model.PriceExtremes;
import capital.scalable.agent.portfolio.model.PriceSource;

import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

/**
 * Daily price bars in MongoDB, one document per instrument per civil day.
 *
 * <p>Reads go through Spring Data; the write does not. Folding an observation into a bar needs
 * {@code $setOnInsert}, {@code $max} and {@code $min} applied atomically to a document that may not
 * exist yet, which a read-modify-save cannot do without a lock.
 *
 * <p>The operators do it in the server, one round trip for the whole cycle — and that is what makes
 * capture order-independent: {@code $max} cannot lower a high however many times it runs.
 */
@Repository
public class MongoPriceHistoryRepository implements PriceHistoryRepository {

	private final PriceHistoryDocumentRepository documents;

	private final MongoTemplate mongo;

	public MongoPriceHistoryRepository(PriceHistoryDocumentRepository documents,
			MongoTemplate mongo) {
		this.documents = documents;
		this.mongo = mongo;
	}

	@Override
	public void capture(List<Observation> observations, LocalDate date, Instant at) {
		if (observations.isEmpty()) {
			return;
		}
		BulkOperations bulk =
				this.mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, PriceHistoryEntity.class);
		int writes = 0;
		for (Observation observed : observations) {
			if (Objects.isNull(observed.price())) {
				continue;   // an unpriced instrument has no bar to contribute to
			}
			Decimal128 price = new Decimal128(observed.price());
			Update update = new Update()
					.setOnInsert("isin", observed.isin())
					.setOnInsert("date", date)
					.setOnInsert("open", price)
					.max("high", price)
					.min("low", price)
					.set("close", price)
					.set("currency", observed.currency())
					.set("observedAt", at)
					.set("source", PriceSource.OBSERVED.name());
			// Written every cycle. The gap is judged against the live price, so a move that
			// reverses intraday is flagged and cleared again — the session's last write settles it.
			//
			// Nulls are set for that reason: a classification that stops applying must clear.
			update.set("anomaly",
					Objects.isNull(observed.anomaly()) ? null : observed.anomaly().name());
			update.set("ratio",
					Objects.isNull(observed.ratio()) ? null : new Decimal128(observed.ratio()));

			bulk.upsert(Query.query(Criteria.where("_id")
					.is(PriceHistoryEntity.idFor(observed.isin(), date))), update);
			writes++;
		}
		if (writes == 0) {
			// Every observation was unpriced. The driver rejects a bulk carrying no writes, and
			// that exception would surface as a lost cycle rather than as the no-op it is.
			return;
		}
		bulk.execute();
	}

	@Override
	public int seed(String isin, Map<LocalDate, BigDecimal> closes, String currency, Instant at,
			String timeframe) {
		if (closes.isEmpty()) {
			return 0;
		}
		BulkOperations bulk =
				this.mongo.bulkOps(BulkOperations.BulkMode.UNORDERED, PriceHistoryEntity.class);
		// The oldest day that will actually be written, not the oldest the broker mentioned.
		//
		// An unreadable price at the start is skipped below, and stamping from it would leave the
		// seed unstamped — re-fetched every tick, the one thing the stamp exists to stop.
		LocalDate oldest = closes.entrySet().stream()
				.filter(day -> Objects.nonNull(day.getValue()))
				.map(Map.Entry::getKey)
				.min(LocalDate::compareTo)
				.orElse(null);
		int writes = 0;
		for (Map.Entry<LocalDate, BigDecimal> day : closes.entrySet()) {
			if (Objects.isNull(day.getValue())) {
				continue;
			}
			// Every field on insert, nothing on update: an observed day keeps its full bar, and a
			// second run writes nothing at all.
			Update update = new Update()
					.setOnInsert("isin", isin)
					.setOnInsert("date", day.getKey())
					.setOnInsert("close", new Decimal128(day.getValue()))
					.setOnInsert("currency", currency)
					.setOnInsert("observedAt", at)
					.setOnInsert("source", PriceSource.CHART.name());
			// Only the oldest day the broker returned carries the stamp: it is the one that says
			// "nothing older exists", which is what stops this instrument being asked again.
			//
			// Set, not setOnInsert — unlike the price fields. The instrument this exists for is
			// the one whose short history is already stored, so its oldest row is never an
			// insert, and a stamp that only lands on insert would never land at all.
			if (day.getKey().equals(oldest)) {
				update.set("seededFrom", timeframe).set("askedAt", at);
			}
			bulk.upsert(Query.query(Criteria.where("_id")
					.is(PriceHistoryEntity.idFor(isin, day.getKey()))), update);
			writes++;
		}
		if (writes == 0) {
			return 0;
		}
		// The driver reports what it actually inserted, which is the only honest count here —
		// every other day in the range was already held and was left alone.
		return bulk.execute().getUpserts().size();
	}

	@Override
	public Map<String, List<PriceBar>> between(List<String> isins, LocalDate from, LocalDate to) {
		if (isins.isEmpty() || from.isAfter(to)) {
			return Map.of();
		}
		Query query = Query.query(Criteria.where("isin").in(isins).and("date").gte(from).lte(to));
		Map<String, List<PriceBar>> bars = new LinkedHashMap<>();
		for (PriceHistoryEntity entity : this.mongo.find(query, PriceHistoryEntity.class)) {
			bars.computeIfAbsent(entity.isin(), key -> new ArrayList<>()).add(toBar(entity));
		}
		// Sorted here rather than by the query, so the caller can rely on the order without the
		// index having to serve it for a set of ISINs.
		bars.values().forEach(list -> list.sort(Comparator.comparing(PriceBar::date)));
		return Map.copyOf(bars);
	}

	@Override
	public Optional<PriceBar> on(String isin, LocalDate date) {
		return this.documents.findById(PriceHistoryEntity.idFor(isin, date))
				.map(MongoPriceHistoryRepository::toBar);
	}

	@Override
	public Map<String, PriceBar> on(List<String> isins, LocalDate date) {
		if (isins.isEmpty()) {
			return Map.of();
		}
		Map<String, PriceBar> bars = new LinkedHashMap<>();
		this.documents.findByIsinInAndDate(isins, date)
				.forEach(entity -> bars.put(entity.isin(), toBar(entity)));
		return bars;
	}

	@Override
	public Optional<PriceBar> latestBefore(String isin, LocalDate exclusiveEnd) {
		return this.documents.findFirstByIsinAndDateLessThanOrderByDateDesc(isin, exclusiveEnd)
				.map(MongoPriceHistoryRepository::toBar);
	}

	@Override
	public Optional<PriceBar> latestOnOrBefore(String isin, LocalDate target) {
		return this.documents.findFirstByIsinAndDateLessThanEqualOrderByDateDesc(isin, target)
				.map(MongoPriceHistoryRepository::toBar);
	}

	@Override
	public Map<String, Coverage> coverage(List<String> isins, LocalDate from) {
		if (isins.isEmpty()) {
			return Map.of();
		}
		// Rows in the window, and the stamp on the oldest row overall — the stamp may sit before
		// the window when the broker's floor is older than what is being asked for.
		//
		// Sorted on the compound index's own order, so the group reads it rather than sorting
		// eleven thousand rows in memory on every tick. Within one ISIN the first document is
		// still its earliest day, which is what $first is asked for.
		Aggregation aggregation = Aggregation.newAggregation(
				Aggregation.match(Criteria.where("isin").in(isins)),
				Aggregation.sort(org.springframework.data.domain.Sort.by("isin", "date")),
				Aggregation.group("isin")
						.sum(org.springframework.data.mongodb.core.aggregation.ConditionalOperators
								.when(Criteria.where("date").gte(from)).then(1).otherwise(0))
						.as("rows")
						.first("date").as("earliest")
						.first("seededFrom").as("seededFrom")
						.first("askedAt").as("askedAt"));
		Map<String, Coverage> out = new LinkedHashMap<>();
		for (CoverageRow row : this.mongo
				.aggregate(aggregation, PriceHistoryEntity.class, CoverageRow.class)) {
			out.put(row.id(), new Coverage(row.rows(), row.earliest(), row.seededFrom(), row.askedAt()));
		}
		return Map.copyOf(out);
	}

	/**
	 * One group of the coverage aggregation, mapped rather than read out of a raw document.
	 *
	 * <p>Typed so the stored date comes back through the same converter that wrote it. Reading
	 * the raw {@code Date} and choosing a zone by hand returns the previous day wherever the two
	 * disagree, which is every offset east of UTC.
	 *
	 * <p>{@code id} rather than {@code isin}: the group key is {@code _id}, and that is the
	 * property name the mapper resolves it to.
	 */
	private record CoverageRow(String id, int rows, LocalDate earliest, String seededFrom, Instant askedAt) {
	}

	@Override
	public boolean markAsked(String isin, String timeframe, Instant at) {
		Query oldest = Query.query(Criteria.where("isin").is(isin))
				.with(org.springframework.data.domain.Sort.by("date"))
				.limit(1);
		PriceHistoryEntity row = this.mongo.findOne(oldest, PriceHistoryEntity.class);
		if (Objects.isNull(row)) {
			return false;
		}
		this.mongo.updateFirst(Query.query(Criteria.where("_id").is(row.id())),
				new Update().set("seededFrom", timeframe).set("askedAt", at), PriceHistoryEntity.class);
		return true;
	}

	@Override
	public Map<String, LocalDate> earliestDates(List<String> isins) {
		if (isins.isEmpty()) {
			return Map.of();
		}
		Aggregation aggregation = Aggregation.newAggregation(
				Aggregation.match(Criteria.where("isin").in(isins)),
				Aggregation.group("isin").min("date").as("earliest"));
		Map<String, LocalDate> out = new LinkedHashMap<>();
		for (CoverageRow row : this.mongo
				.aggregate(aggregation, PriceHistoryEntity.class, CoverageRow.class)) {
			if (Objects.nonNull(row.earliest())) {
				out.put(row.id(), row.earliest());
			}
		}
		return Map.copyOf(out);
	}

	@Override
	public Optional<LocalDate> earliestDate(String isin) {
		return this.documents.findFirstByIsinOrderByDateAsc(isin).map(PriceHistoryEntity::date);
	}

	/**
	 * A closed date range, as one criteria chain.
	 *
	 * <p>Not a derived query. Two derived conditions on the same field build two separate
	 * {@code date} expressions and the driver refuses them, and {@code Between} would exclude the
	 * boundary days — losing exactly the day a window measures from.
	 */
	private static Query inclusiveRange(String isin, LocalDate from, LocalDate to) {
		return Query.query(Criteria.where("isin").is(isin).and("date").gte(from).lte(to));
	}

	@Override
	public boolean hasSuspectedSplitBetween(String isin, LocalDate from, LocalDate to) {
		if (from.isAfter(to)) {
			return false;
		}
		Query query = inclusiveRange(isin, from, to)
				.addCriteria(Criteria.where("anomaly").is(PriceAnomaly.SUSPECTED_SPLIT.name()));
		return this.mongo.exists(query, PriceHistoryEntity.class);
	}

	@Override
	public Optional<PriceExtremes> extremes(String isin, LocalDate from, LocalDate to) {
		if (from.isAfter(to)) {
			return Optional.empty();
		}
		List<PriceHistoryEntity> rows =
				this.mongo.find(inclusiveRange(isin, from, to), PriceHistoryEntity.class);
		PriceHistoryEntity highest = rows.stream()
				.filter(row -> Objects.nonNull(row.high()))
				.max(Comparator.comparing(row -> row.high().bigDecimalValue()))
				.orElse(null);
		PriceHistoryEntity lowest = rows.stream()
				.filter(row -> Objects.nonNull(row.low()))
				.min(Comparator.comparing(row -> row.low().bigDecimalValue()))
				.orElse(null);
		if (Objects.isNull(highest) || Objects.isNull(lowest)) {
			return Optional.empty();
		}
		return Optional.of(new PriceExtremes(highest.high().bigDecimalValue(), highest.date(),
				lowest.low().bigDecimalValue(), lowest.date()));
	}

	private static PriceBar toBar(PriceHistoryEntity entity) {
		return new PriceBar(entity.isin(), entity.date(),
				StoredDecimal.read(entity.open()), StoredDecimal.read(entity.high()), StoredDecimal.read(entity.low()),
				StoredDecimal.read(entity.close()), entity.currency(),
				anomaly(entity.anomaly()), StoredDecimal.read(entity.ratio()), source(entity.source()),
				entity.seededFrom());
	}

	/** Null reads as observed: every row written before seeding existed is one the monitor saw. */
	private static PriceSource source(String stored) {
		if (Objects.isNull(stored)) {
			return PriceSource.OBSERVED;
		}
		try {
			return PriceSource.valueOf(stored);
		}
		catch (IllegalArgumentException ex) {
			return PriceSource.OBSERVED;
		}
	}

	/**
	 * Unknown spellings read as no anomaly rather than failing the load: a classification this
	 * version does not recognise must not make an otherwise sound price unreadable.
	 */
	private static PriceAnomaly anomaly(String stored) {
		if (Objects.isNull(stored)) {
			return null;
		}
		try {
			return PriceAnomaly.valueOf(stored);
		}
		catch (IllegalArgumentException ex) {
			return null;
		}
	}
}
