package capital.scalable.agent.holdings.service;

import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.service.SnapshotStoreService;
import java.util.function.Predicate;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.bson.Document;
import org.bson.types.Decimal128;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import capital.scalable.agent.broker.entity.CachedTransaction;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.holdings.model.FollowedInstrument;
import capital.scalable.agent.holdings.model.FollowedInstrument.Tag;
import capital.scalable.agent.holdings.model.ReportDate;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.market.entity.EarningsCalendarEntity;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.portfolio.entity.PriceHistoryEntity;
import capital.scalable.agent.portfolio.entity.PositionEntity;
import capital.scalable.agent.portfolio.entity.PriceHourEntity;
import capital.scalable.agent.portfolio.entity.PriceTickEntity;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.PositionRepository;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;

/**
 * What the console's Holdings & Watchlist page reads: the instruments with stored prices, their
 * daily bars and their report dates.
 *
 * <p>Store-only: it reads the price store, the instrument table, the trade cache and the earnings
 * calendar, and never asks the broker or the market-data provider for anything.
 */
@Service
public class HoldingsBrowserService {

	private final MongoTemplate mongo;

	private final InstrumentRepository instruments;

	private final PriceHistoryRepository prices;

	private final PositionRepository positions;

	private final SnapshotStoreService snapshots;

	private final EarningsCalendarRepository calendar;

	/** Null-valued when logos are off, or in a fixture run. */
	private final ObjectProvider<LogoCache> logos;

	/**
	 * An instrument's newest stored day. On a trading day the monitor rewrites that day's close on
	 * every cycle, so this is the last price it observed, not the day's high.
	 */
	public record Latest(LocalDate date, BigDecimal price, String currency) {
	}

	/** A logo as the reports already collected it. */
	public record Logo(byte[] bytes, String mime) {
	}

	public HoldingsBrowserService(MongoTemplate mongo, InstrumentRepository instruments,
			PriceHistoryRepository prices, PositionRepository positions, SnapshotStoreService snapshots,
			EarningsCalendarRepository calendar, ObjectProvider<LogoCache> logos) {
		this.snapshots = snapshots;
		this.logos = logos;
		this.mongo = mongo;
		this.instruments = instruments;
		this.prices = prices;
		this.positions = positions;
		this.calendar = calendar;
	}

	/** Every held, traded or watched instrument with a stored price day, holdings first, then by name. */
	public List<FollowedInstrument> list() {
		// A name taken off the watchlist keeps its prices, but is followed no more.
		Optional<StoredSnapshot> read = this.snapshots.latest();
		return priced(read).stream().filter(each -> each.tag() != Tag.WATCH || read.isEmpty()
				|| read.get().unpricedIsins().contains(each.isin())
				|| read.get().watchlist().stream().anyMatch(item -> item.isin().equals(each.isin()))).toList();
	}

	/** Every known instrument's name by ISIN, priced or not, sold and no longer watched ones included. */
	public Map<String, String> names() {
		Map<String, String> names = storedNames();
		positions().forEach((isin, holding) -> {
			if (StringUtils.hasText(holding.name())) {
				names.put(isin, holding.name());
			}
		});
		for (InstrumentEntity instrument : this.instruments.all()) {
			if (StringUtils.hasText(instrument.name())) {
				names.put(instrument.isin(), instrument.name());
			}
			else if (StringUtils.hasText(instrument.financeSymbol())) {
				names.putIfAbsent(instrument.isin(), instrument.financeSymbol());
			}
		}
		return names;
	}

	private List<FollowedInstrument> priced(Optional<StoredSnapshot> read) {
		Set<String> priced = new HashSet<>(this.mongo.getCollection(PriceHistoryEntity.COLLECTION)
				.distinct("isin", String.class).into(new ArrayList<>()));
		Map<String, BigDecimal> units = netUnits();
		// The monitor stores open positions every cycle; the trade cache only follows on its own tick.
		Set<String> open = positions().keySet();
		Set<String> unpriced = read.map(StoredSnapshot::unpricedIsins).map(Set::copyOf).orElse(Set.of());
		// The broker's own list decides; the trades alone miss a split or a transfer.
		Predicate<String> held = isin -> open.contains(isin) || ((open.isEmpty() || unpriced.contains(isin))
				&& units.getOrDefault(isin, BigDecimal.ZERO).signum() > 0);
		Map<String, String> names = storedNames();
		List<FollowedInstrument> found = new ArrayList<>();
		for (InstrumentEntity instrument : this.instruments.all()) {
			if (!priced.remove(instrument.isin())) {
				continue;
			}
			String name = StringUtils.hasText(instrument.name()) ? instrument.name()
					: names.getOrDefault(instrument.isin(), instrument.financeSymbol());
			found.add(followed(instrument.isin(), name, instrument.financeSymbol(),
					tagOf(instrument.isin(), held, units.keySet())));
		}
		// A priced instrument the table has no row for still lists, under the best name stored for it.
		for (String isin : priced) {
			found.add(followed(isin, names.get(isin), null, tagOf(isin, held, units.keySet())));
		}
		found.sort(Comparator.comparing((FollowedInstrument each) -> each.tag().ordinal())
				.thenComparing(each -> Objects.requireNonNullElse(each.name(), each.isin())
						.toLowerCase(Locale.ROOT)));
		return found;
	}

	/** When the portfolio was last read from the broker, from the ingest record, or null before the first. */
	public Instant lastSynced() {
		Document state = this.mongo.findOne(new Query(Criteria.where("_id").is("SNAPSHOT")), Document.class,
				"ingest_state");
		Date at = Objects.isNull(state) ? null : state.getDate("lastSuccess");
		return Objects.isNull(at) ? null : at.toInstant();
	}

	/** Any instrument with a stored price day, on the list or not: an old brief still links to it. */
	public Optional<FollowedInstrument> find(String isin) {
		return priced(this.snapshots.latest()).stream().filter(each -> each.isin().equals(isin)).findFirst();
	}

	/** Each instrument's newest stored day, keyed by ISIN, in one aggregation over the price store. */
	public Map<String, Latest> latest() {
		Aggregation newest = Aggregation.newAggregation(
				Aggregation.sort(Sort.by(Sort.Order.asc("isin"), Sort.Order.desc("date"))),
				Aggregation.group("isin").first("$$ROOT").as("bar"));
		Map<String, Latest> found = new HashMap<>();
		for (Document row : this.mongo.aggregate(newest, PriceHistoryEntity.COLLECTION, Document.class)) {
			// Read through the entity, so the day converts exactly as every other price read does.
			PriceHistoryEntity bar = this.mongo.getConverter().read(PriceHistoryEntity.class, row.get("bar", Document.class));
			if (Objects.nonNull(bar.close())) {
				found.put(bar.isin(), new Latest(bar.date(), bar.close().bigDecimalValue(), bar.currency()));
			}
		}
		return found;
	}

	/** Every stored day for the instrument, oldest first. */
	public List<PriceBar> history(String isin, LocalDate today) {
		Optional<LocalDate> first = this.prices.earliestDate(isin);
		if (first.isEmpty()) {
			return List.of();
		}
		return this.prices.between(List.of(isin), first.get(), today).getOrDefault(isin, List.of());
	}

	/** A short chart: its span, where its prices are kept, and the least time between two of them. */
	public enum Span {
		DAY(Period.ofDays(1), PriceTickEntity.COLLECTION, Duration.ofMinutes(1)),
		WEEK(Period.ofDays(7), PriceTickEntity.COLLECTION, Duration.ofMinutes(5)),
		MONTH(Period.ofMonths(1), PriceHourEntity.COLLECTION, Duration.ofHours(1));

		private final Period length;

		private final String collection;

		private final Duration every;

		Span(Period length, String collection, Duration every) {
			this.length = length;
			this.collection = collection;
			this.every = every;
		}
	}

	/** One price a monitor cycle saw. */
	public record Tick(Instant at, BigDecimal price) {
	}

	/**
	 * The instrument's prices over the span ending at its newest one, oldest first, opened by the last
	 * price before the span. When nothing that old is kept, a day is what there is of it, and a week or a
	 * month is empty: the daily closes cover those better than a few stored hours.
	 */
	public List<Tick> ticks(String isin, Span span) {
		// No longer followed has no newest price to find, and looking would read every row there is.
		if (this.snapshots.latest().filter(read -> Stream.concat(read.holdings().stream().map(Holding::isin),
				read.watchlist().stream().map(WatchItem::isin)).noneMatch(isin::equals)
				&& !read.unpricedIsins().contains(isin)).isPresent()) {
			return List.of();
		}
		Optional<Tick> newest = lastTick(span, isin, null);
		if (newest.isEmpty()) {
			return List.of();
		}
		Instant from = newest.get().at().atOffset(ZoneOffset.UTC).minus(span.length).toInstant();
		Optional<Tick> before = lastTick(span, isin, from);
		if (before.isEmpty() && span != Span.DAY) {
			return List.of();
		}
		Map<Long, Tick> steps = new LinkedHashMap<>();
		Query since = ticksOf(isin, Criteria.where("at").gt(from)).with(Sort.by("at"));
		for (Document row : this.mongo.find(since, Document.class, span.collection)) {
			Tick tick = tick(isin, row);
			steps.put(tick.at().getEpochSecond() / span.every.toSeconds(), tick);
		}
		List<Tick> found = new ArrayList<>(before.stream().toList());
		found.addAll(steps.values());
		// One price draws no line.
		return found.size() < 2 ? List.of() : found;
	}

	private Optional<Tick> lastTick(Span span, String isin, Instant upTo) {
		Criteria when = Objects.isNull(upTo) ? Criteria.where("at").exists(true) : Criteria.where("at").lte(upTo);
		return Optional.ofNullable(this.mongo.findOne(ticksOf(isin, when).with(Sort.by(Sort.Direction.DESC, "at")),
				Document.class, span.collection)).map(row -> tick(isin, row));
	}

	private static Query ticksOf(String isin, Criteria when) {
		String price = "prices." + isin;
		Query query = new Query(when.and(price).exists(true));
		query.fields().include("at", price);
		return query;
	}

	private static Tick tick(String isin, Document row) {
		return new Tick(row.getDate("at").toInstant(),
				row.get("prices", Document.class).get(isin, Decimal128.class).bigDecimalValue());
	}

	/** The logo the reports already cached; never fetched here. */
	public Optional<Logo> logo(String isin) {
		LogoCache cache = this.logos.getIfAvailable();
		if (Objects.isNull(cache)) {
			return Optional.empty();
		}
		return cache.cachedLogo(isin).map(bytes -> new Logo(bytes, LogoCache.mimeOf(bytes)));
	}

	/** Every stored report date of the instrument from a day to a day, both inclusive. */
	public List<ReportDate> reportDates(String isin, LocalDate from, LocalDate to) {
		Map<LocalDate, ReportDate> days = new TreeMap<>();
		for (EarningsCalendarRepository.Entry entry : this.calendar.inRange(from, to)) {
			if (isin.equals(entry.isin())) {
				// Two entries for a day: the one with an actual figure wins.
				days.merge(entry.date(), report(entry), (kept, other) -> kept.reported() ? kept : other);
			}
		}
		return List.copyOf(days.values());
	}

	/** One stored report date with who reports it; tag is null for a name that is not followed. */
	public record Dated(String isin, String name, String symbol, Tag tag, ReportDate report) {
	}

	/** Every stored report date from a day to a day, both inclusive, oldest first then by name. */
	public List<Dated> reportsBetween(LocalDate from, LocalDate to) {
		Map<String, FollowedInstrument> followed = new HashMap<>();
		list().forEach(each -> followed.put(each.isin(), each));
		List<Dated> found = new ArrayList<>();
		for (EarningsCalendarRepository.Entry entry : this.calendar.inRange(from, to)) {
			FollowedInstrument known = Objects.isNull(entry.isin()) ? null : followed.get(entry.isin());
			String name = Objects.nonNull(known) ? known.name()
					: StringUtils.hasText(entry.name()) ? entry.name() : entry.symbol();
			found.add(new Dated(entry.isin(), name, entry.symbol(),
					Objects.isNull(known) ? null : known.tag(), report(entry)));
		}
		found.sort(Comparator.comparing((Dated each) -> each.report().date())
				.thenComparing(each -> each.name().toLowerCase(Locale.ROOT)));
		return found;
	}

	/** Whether the instrument is one that reports earnings at all; funds are marked not to. */
	public boolean reportsEarnings(String isin) {
		return this.instruments.find(isin).map(each -> !Boolean.FALSE.equals(each.reportsEarnings()))
				.orElse(true);
	}

	/** The latest stored report date before today, or today's once its result is out. */
	public Optional<ReportDate> lastReport(String isin, LocalDate today) {
		return this.calendar.latestOnOrBefore(isin, today)
				.filter(entry -> entry.reported() || entry.date().isBefore(today))
				.or(() -> this.calendar.latestOnOrBefore(isin, today.minusDays(1))).map(HoldingsBrowserService::report);
	}

	/** The soonest stored report date from today on that has no result yet. */
	public Optional<ReportDate> nextReport(String isin, LocalDate today) {
		return this.calendar.earliestAfter(isin, today)
				.filter(entry -> !entry.reported() || entry.date().isAfter(today))
				.or(() -> this.calendar.earliestAfter(isin, today.plusDays(1))).map(HoldingsBrowserService::report);
	}

	private static ReportDate report(EarningsCalendarRepository.Entry entry) {
		return new ReportDate(entry.date(), entry.time(), entry.epsEstimate(), entry.epsActual(),
				entry.epsCurrency(), entry.reported());
	}

	private static Tag tagOf(String isin, Predicate<String> held, Set<String> traded) {
		return held.test(isin) ? Tag.HOLDING : traded.contains(isin) ? Tag.SOLD : Tag.WATCH;
	}

	private static FollowedInstrument followed(String isin, String name, String symbol, Tag tag) {
		return new FollowedInstrument(isin, Objects.requireNonNullElse(name, isin), symbol, tag);
	}

	/**
	 * A name for every instrument the stores know one for: its latest trade's, else its earnings
	 * calendar entry's. Discovery adds an instrument by ISIN and symbol alone, so the table often has none.
	 */
	private Map<String, String> storedNames() {
		Map<String, String> names = new HashMap<>();
		Aggregation latestTrade = Aggregation.newAggregation(
				Aggregation.match(Criteria.where("isin").ne(null).and("name").ne(null)),
				Aggregation.sort(Sort.by(Sort.Order.desc("occurredAt"))),
				Aggregation.group("isin").first("name").as("name"));
		Aggregation calendarName = Aggregation.newAggregation(
				Aggregation.match(Criteria.where("isin").ne(null).and("name").ne(null)),
				Aggregation.group("isin").first("name").as("name"));
		for (Document row : this.mongo.aggregate(calendarName, EarningsCalendarEntity.COLLECTION, Document.class)) {
			if (StringUtils.hasText(row.getString("name"))) {
				names.put(row.getString("_id"), row.getString("name"));
			}
		}
		// The trade's name wins: it is how the broker itself spells the instrument.
		for (Document row : this.mongo.aggregate(latestTrade, CachedTransaction.COLLECTION, Document.class)) {
			if (StringUtils.hasText(row.getString("name"))) {
				names.put(row.getString("_id"), row.getString("name"));
			}
		}
		return names;
	}

	/** The broker's open positions as the last monitor cycle stored them, keyed by ISIN. */
	public Map<String, Holding> positions() {
		Map<String, Holding> held = new HashMap<>();
		for (PositionEntity stored : this.positions.findAll()) {
			held.put(stored.isin(), PositionCaptureService.holdingOf(stored));
		}
		return held;
	}

	/** Units bought less units sold per instrument across stored, uncancelled trades. */
	private Map<String, BigDecimal> netUnits() {
		Query query = new Query(Criteria.where("type").is("SECURITY").and("cancelled").is(false)
				.and("kind").in("BUY", "SELL"));
		query.fields().include("isin").include("kind").include("quantity");
		Map<String, BigDecimal> units = new HashMap<>();
		for (Document trade : this.mongo.find(query, Document.class, CachedTransaction.COLLECTION)) {
			String isin = trade.getString("isin");
			Object quantity = trade.get("quantity");
			if (Objects.isNull(isin) || !(quantity instanceof Decimal128 stored)) {
				continue;
			}
			BigDecimal amount = stored.bigDecimalValue().abs();
			units.merge(isin, "BUY".equals(trade.getString("kind")) ? amount : amount.negate(),
					BigDecimal::add);
		}
		// A sale's rounding residue is not a position.
		units.replaceAll((isin, net) -> net.abs().compareTo(new BigDecimal("0.000001")) < 0 ? BigDecimal.ZERO : net);
		return units;
	}
}
