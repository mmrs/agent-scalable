package capital.scalable.agent.holdings.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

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
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.holdings.model.FollowedInstrument;
import capital.scalable.agent.holdings.model.FollowedInstrument.Tag;
import capital.scalable.agent.holdings.model.ReportDate;
import capital.scalable.agent.market.client.LogoCache;
import capital.scalable.agent.market.entity.EarningsCalendarEntity;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.portfolio.entity.PriceHistoryEntity;
import capital.scalable.agent.portfolio.entity.PositionEntity;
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
			PriceHistoryRepository prices, PositionRepository positions,
			EarningsCalendarRepository calendar, ObjectProvider<LogoCache> logos) {
		this.logos = logos;
		this.mongo = mongo;
		this.instruments = instruments;
		this.prices = prices;
		this.positions = positions;
		this.calendar = calendar;
	}

	/** Every instrument with at least one stored price day, holdings first, then by name. */
	public List<FollowedInstrument> list() {
		Set<String> priced = new HashSet<>(this.mongo.getCollection(PriceHistoryEntity.COLLECTION)
				.distinct("isin", String.class).into(new ArrayList<>()));
		Map<String, BigDecimal> units = netUnits();
		// The monitor stores open positions every cycle; the trade cache only follows on its own tick.
		Set<String> open = positions().keySet();
		Map<String, String> names = storedNames();
		List<FollowedInstrument> found = new ArrayList<>();
		for (InstrumentEntity instrument : this.instruments.all()) {
			if (!priced.remove(instrument.isin())) {
				continue;
			}
			String name = StringUtils.hasText(instrument.name()) ? instrument.name()
					: names.getOrDefault(instrument.isin(), instrument.financeSymbol());
			found.add(followed(instrument.isin(), name, instrument.financeSymbol(), units, open));
		}
		// A priced instrument the table has no row for still lists, under the best name stored for it.
		for (String isin : priced) {
			found.add(followed(isin, names.get(isin), null, units, open));
		}
		found.sort(Comparator.comparing((FollowedInstrument each) -> each.tag().ordinal())
				.thenComparing(each -> Objects.requireNonNullElse(each.name(), each.isin())
						.toLowerCase(Locale.ROOT)));
		return found;
	}

	public Optional<FollowedInstrument> find(String isin) {
		return list().stream().filter(each -> each.isin().equals(isin)).findFirst();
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

	/** The latest stored report date before today. */
	public Optional<ReportDate> lastReport(String isin, LocalDate today) {
		return this.calendar.latestOnOrBefore(isin, today.minusDays(1)).map(HoldingsBrowserService::report);
	}

	/** The soonest stored report date from today on. */
	public Optional<ReportDate> nextReport(String isin, LocalDate today) {
		return this.calendar.earliestAfter(isin, today).map(HoldingsBrowserService::report);
	}

	private static ReportDate report(EarningsCalendarRepository.Entry entry) {
		return new ReportDate(entry.date(), entry.time(), entry.epsEstimate(), entry.epsActual(),
				entry.epsCurrency(), entry.reported());
	}

	private static FollowedInstrument followed(String isin, String name, String symbol,
			Map<String, BigDecimal> units, Set<String> open) {
		BigDecimal net = units.get(isin);
		Tag tag;
		if (open.contains(isin) || (Objects.nonNull(net) && net.signum() > 0)) {
			tag = Tag.HOLDING;
		}
		else {
			tag = Objects.nonNull(net) ? Tag.SOLD : Tag.WATCH;
		}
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
