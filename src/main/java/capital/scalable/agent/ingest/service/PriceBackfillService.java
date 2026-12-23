package capital.scalable.agent.ingest.service;

import capital.scalable.agent.broker.service.DaySkips;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import java.util.function.Consumer;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.config.LiveSettings;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import java.util.ArrayList;

/**
 * Seeds the price store from the broker's own chart history, once.
 *
 * <p>A one-shot, not a schedule. Sales keep settling forever, which is why enrichment ticks; a
 * seed finishes. Wrapping it in a tick, a batch size and a work-list query would be machinery
 * around a job that ends.
 *
 * <p>Close only. The chart series carries no high or low at any timeframe, so a seeded day has a
 * close and nothing else — filling the rest with the close would state a range nobody measured.
 *
 * <p>Insert-only, so a day the monitor actually watched keeps its full bar and a second run writes
 * nothing.
 */
@Slf4j
@Service
public class PriceBackfillService {

	/**
	 * The timeframes that return one point per trading day.
	 *
	 * <p>Only these may seed a daily store. {@code 7d} and {@code 1m} are intraday, {@code 1y} is
	 * every third day and {@code max} is monthly — each would leave a grid that does not match
	 * what capture writes, and a sparse one reads as history the store does not have.
	 */
	private static final Map<String, Integer> DAILY = Map.of("3m", 93, "6m", 183);

	/**
	 * Trading days per calendar week, for turning a span into an expected row count.
	 *
	 * <p>Not a tunable: it is what a week is. Holidays are absorbed by the configured fraction
	 * rather than by a calendar the agent does not have — 180 days gives 128 weekdays and the
	 * broker returned 127, the difference being Good Friday, Easter Monday and 1 May.
	 */
	private static final int TRADING_DAYS_PER_WEEK = 5;

	/**
	 * How far past a request's start the oldest returned day must sit before it counts as the
	 * broker's floor rather than the window's edge.
	 *
	 * <p>A window can open on a Saturday or over Easter, so the first trading day inside it is
	 * routinely a few days late — that is the window truncating the series, and asking wider would
	 * genuinely return more. A week of missing trading days at the start is not a weekend.
	 */
	private static final int FLOOR_MARGIN_DAYS = 7;

	private final ScClient client;

	/** Names that gave no chart, which may leave no row to stamp: not topped up again that day. */
	private final DaySkips chartless;

	private final PriceHistoryRepository history;

	private final ZoneId localZone;

	private final Clock clock;

	/** Read at each run, so a changed pause or coverage applies to the next backfill. */
	private final Supplier<PriceProperties> properties;

	/** Told what stopped a run, so an ended session is recorded and a rate limit starts the pause. */
	private final Consumer<BrokerException> refused;

	/** Refuses while the shared pause runs, which another refusal would only start again. */
	private final Runnable pause;

	@Autowired
	public PriceBackfillService(ScClient client, PriceHistoryRepository history, ZoneId localZone,
			Clock clock, LiveSettings settings, SessionIngestService session, RateLimitBreakerService breaker) {
		this(client, history, localZone, clock, () -> settings.get(PriceProperties.class), refusal -> {
			if (refusal instanceof BrokerException.RateLimited limited && limited.isRefusal()) {
				breaker.trip();
			}
			session.refused(refusal);
		}, breaker::refuseIfOpen);
	}

	/** Fixed values, for a test. */
	public PriceBackfillService(ScClient client, PriceHistoryRepository history, ZoneId localZone,
			Clock clock, PriceProperties properties) {
		this(client, history, localZone, clock, () -> properties, refusal -> { }, () -> { });
	}

	private PriceBackfillService(ScClient client, PriceHistoryRepository history, ZoneId localZone,
			Clock clock, Supplier<PriceProperties> properties, Consumer<BrokerException> refused, Runnable pause) {
		this.client = client;
		this.history = history;
		this.localZone = localZone;
		this.clock = clock;
		this.properties = properties;
		this.refused = refused;
		this.pause = pause;
		this.chartless = new DaySkips(clock);
	}

	/** What one run did, per instrument and in total. */
	public record Seeded(int instruments, int daysWritten, int skipped, int failed,
			List<String> problems) {
	}

	public static boolean isDailyTimeframe(String timeframe) {
		return DAILY.containsKey(normalised(timeframe));
	}

	public static Set<String> dailyTimeframes() {
		return DAILY.keySet();
	}

	private static String normalised(String timeframe) {
		return Objects.isNull(timeframe) ? "" : timeframe.strip().toLowerCase(Locale.ROOT);
	}

	/** How many trading days a timeframe is expected to hold. */
	public static int expectedRows(String timeframe) {
		return DAILY.getOrDefault(normalised(timeframe), 0) * TRADING_DAYS_PER_WEEK / 7;
	}

	/**
	 * Whether there is anything left worth fetching for this instrument.
	 *
	 * <p>Three ways, and only the first is about holding enough: enough of the window is held,
	 * counted in rows rather than judged from the oldest date. One date says nothing about the
	 * holes behind it, and an instrument holding 51 of 127 days read as covered under that rule.
	 *
	 * <p>The other two are about there being nothing left to ask for, which is what stops a
	 * permanent retry — {@link #floorProven} when the series does not reach that far back, and
	 * {@link #alreadyAsked} when this exact question has been put to the broker already.
	 */
	private boolean covered(PriceHistoryRepository.Coverage held, String timeframe,
			LocalDate today) {
		if (Objects.isNull(held)) {
			return false;
		}
		return held.rows() >= expectedRows(timeframe)
				* this.properties.get().backfillCoveragePct().doubleValue() / 100
				|| answerStands(held)
						&& (floorProven(held, today) || alreadyAsked(held, timeframe));
	}

	private boolean answerStands(PriceHistoryRepository.Coverage held) {
		return Objects.nonNull(held.askedAt()) && held.askedAt()
				.isAfter(this.clock.instant().minus(this.properties.get().backfillAnswerStands()));
	}

	/**
	 * Whether a request at least this wide has already been answered.
	 *
	 * <p>The sparse case, and it is not hypothetical: one instrument on this account returns
	 * seventeen points across a full six months.
	 *
	 * <p>The broker is giving everything it has, so the row count will never be met, and it reaches
	 * the window's edge, so no gap proves anything. Only the asking does.
	 *
	 * <p>Narrower does not count. A 3m stamp on a series that filled its window says nothing about
	 * the three months before it.
	 */
	private static boolean alreadyAsked(PriceHistoryRepository.Coverage held, String timeframe) {
		if (Objects.isNull(held.seededFrom())) {
			return false;
		}
		return DAILY.getOrDefault(normalised(held.seededFrom()), 0)
				>= DAILY.getOrDefault(normalised(timeframe), 0);
	}

	/**
	 * Whether the broker has already shown it holds nothing older than this instrument's oldest row.
	 *
	 * <p>The earlier request reached back to its own start and came back beginning well after it.
	 * That gap is the answer: the series does not exist there.
	 *
	 * <p>Which timeframe proved it does not matter. A listing that IPO'd last week is missing from
	 * a three-month request for the same reason a six-month one would miss it.
	 *
	 * <p>Measured against today's reach rather than the reach on the day of the seed, which is the
	 * safe direction: as today advances the start slides earlier, the gap closes, and a stamp that
	 * was only ever the window's edge stops counting rather than starts.
	 */
	private static boolean floorProven(PriceHistoryRepository.Coverage held, LocalDate today) {
		if (Objects.isNull(held.seededFrom()) || Objects.isNull(held.earliest())) {
			return false;
		}
		int days = DAILY.getOrDefault(normalised(held.seededFrom()), 0);
		if (days == 0) {
			return false;
		}
		return held.earliest().isAfter(today.minusDays(days).plusDays(FLOOR_MARGIN_DAYS));
	}

	/** Which of these still need seeding, decided in one read rather than one per name. */
	public List<String> needing(List<String> isins, String timeframe) {
		LocalDate today = LocalDate.ofInstant(this.clock.instant(), this.localZone);
		LocalDate from = today.minusDays(DAILY.getOrDefault(normalised(timeframe), 0));
		Map<String, PriceHistoryRepository.Coverage> held = this.history.coverage(isins, from);
		return isins.stream().filter(isin -> !this.chartless.contains(isin)
				&& !covered(held.get(isin), timeframe, today)).toList();
	}

	/**
	 * Seeds every named instrument from one chart read each.
	 *
	 * <p>A failure on one name is recorded and the rest continue: a single unquotable instrument
	 * must not cost the whole seed.
	 *
	 * <p>A rate limit or an ended session is the exception and stops the run, because every later
	 * read would be refused alike. The rows already written stay and a re-run resumes — which
	 * is what insert-only buys.
	 */
	public Seeded seed(List<String> isins, String timeframe, String currency) {
		return seed(isins, timeframe, currency, false, Integer.MAX_VALUE);
	}

	/** At most {@code limit} instruments fetched, the rest left for the next pass. */
	public Seeded seed(List<String> isins, String timeframe, String currency, int limit) {
		return seed(isins, timeframe, currency, false, limit);
	}

	/**
	 * @param force fetch every instrument, including those that already hold history — what a
	 *     wider timeframe needs, since an instrument seeded from 3m looks covered to a 6m run
	 */
	public Seeded seed(List<String> isins, String timeframe, String currency, boolean force) {
		return seed(isins, timeframe, currency, force, Integer.MAX_VALUE);
	}

	public Seeded seed(List<String> isins, String timeframe, String currency, boolean force,
			int limit) {
		Instant at = this.clock.instant();
		LocalDate today = LocalDate.ofInstant(at, this.localZone);
		int instruments = 0;
		int days = 0;
		int skipped = 0;
		int failed = 0;
		int empty = 0;
		List<String> problems = new ArrayList<>();
		// One read for the whole set. Asked per instrument this is eighty-six round trips to a
		// remote replica set, on a thread the monitor shares.
		// Forced, only the batch is fetched, so only the batch is read.
		Map<String, PriceHistoryRepository.Coverage> held = this.history.coverage(
				force ? isins.subList(0, Math.min(limit, isins.size())) : isins,
				today.minusDays(DAILY.getOrDefault(normalised(timeframe), 0)));

		boolean first = true;
		for (String isin : isins) {
			// Asked of the store, not the broker. An instrument that already holds history needs
			// no chart call at all, which is what makes re-running cost one call for one new name
			// rather than eighty-six — and it is the eighty-six that draws a refusal.
			if (!force && covered(held.get(isin), timeframe, today)) {
				skipped++;
				continue;
			}
			if (instruments + failed >= limit) {
				// The batch is spent. Whatever is left is picked up by the next pass, which is
				// what keeps a scheduled top-up from holding the one scheduler thread.
				break;
			}
			// Between calls, never before the first: the pause exists to keep a sustained run
			// under the broker's limit, and a lone call is not a sustained run.
			if (!first) {
				settle();
			}
			first = false;
			try {
				this.pause.run();
				Map<LocalDate, BigDecimal> closes = closesFrom(
						this.client.run("broker chart",
								Map.of("isin", isin, "timeframe", timeframe)),
						today);
				days += this.history.seed(isin, closes, currency, at, normalised(timeframe));
				// Recorded whatever came back, or the next tick asks again; a wider answer that
				// still stands is kept.
				PriceHistoryRepository.Coverage before = held.get(isin);
				boolean marked = Objects.nonNull(before) && answerStands(before)
						&& alreadyAsked(before, timeframe) || this.history.markAsked(isin, normalised(timeframe), at);
				if (closes.isEmpty()) {
					empty += marked ? 1 : 0;
					if (!marked) {
						this.chartless.add(isin);
					}
					log.debug("Price backfill: {} returned no chart points at {}.", isin, timeframe);
				}
				instruments++;
			}
			catch (BrokerException.RateLimited | BrokerException.SessionExpired
					| BrokerException.NotAllowListed | BrokerException.NotInstalled ex) {
				// Stop, rather than spending the rest of the list on refusals. What is written is
				// written; a re-run picks up exactly where this left off.
				failed++;
				problems.add(isin + ": " + ex.getMessage());
				log.warn("Price backfill stopped at {}: {}", isin, ex.getMessage());
				this.refused.accept(ex);
				break;
			}
			catch (RuntimeException ex) {
				failed++;
				this.chartless.add(isin);
				problems.add(isin + ": " + ex.getMessage());
				log.warn("Price backfill failed for {}: {}", isin, ex.getMessage());
			}
		}
		log.info("Price backfill: {} instrument(s), {} day(s) written, {} already held, {} failed.",
				instruments, days, skipped, failed);
		if (empty > 0) {
			// Said out loud. A name the broker has no history for is otherwise indistinguishable
			// from one that was simply already covered.
			log.info("Price backfill: {} instrument(s) had no chart history at {} and will "
					+ "not be asked again for {} days.", empty, normalised(timeframe),
					this.properties.get().backfillAnswerStands().toDays());
		}
		return new Seeded(instruments, days, skipped, failed, List.copyOf(problems));
	}

	/** Waits out the configured pause, and treats an interrupt as a reason to stop waiting. */
	private void settle() {
		Duration pause = this.properties.get().backfillPause();
		if (pause.isZero() || pause.isNegative()) {
			return;
		}
		try {
			Thread.sleep(pause.toMillis());
		}
		catch (InterruptedException ex) {
			// Restored rather than swallowed: whoever interrupted this wants it to end, and a
			// caller further up has to be able to see that.
			Thread.currentThread().interrupt();
		}
	}

	/**
	 * One close per civil day, from a series that may carry several points per day.
	 *
	 * <p>The last point of a day is its close, which is what the daily timeframes give directly and
	 * what a finer one reduces to. Filed under the market's civil date, the same key capture uses.
	 *
	 * <p>Today is skipped. The last point of a live series is the current price, not a close, and
	 * writing it as one would freeze a mid-session figure into the day's row.
	 */
	private Map<LocalDate, BigDecimal> closesFrom(JsonNode raw, LocalDate today) {
		JsonNode points = raw.path("data").path("data_points");
		if (!points.isArray()) {
			points = raw.path("data_points");
		}
		Map<LocalDate, BigDecimal> closes = new LinkedHashMap<>();
		for (JsonNode point : points) {
			LocalDate day = dayOf(point.path("timestamp_utc").asString(""));
			BigDecimal price = decimal(point.path("mid_price"));
			if (Objects.isNull(day) || Objects.isNull(price) || !day.isBefore(today)) {
				continue;
			}
			closes.put(day, price);   // later points overwrite earlier ones: the last is the close
		}
		return closes;
	}

	private LocalDate dayOf(String stamp) {
		try {
			return OffsetDateTime.parse(stamp).atZoneSameInstant(this.localZone).toLocalDate();
		}
		catch (RuntimeException ex) {
			return null;   // an unreadable stamp is a point we cannot file, never today's
		}
	}

	private static BigDecimal decimal(JsonNode node) {
		if (node.isMissingNode() || node.isNull()) {
			return null;
		}
		try {
			BigDecimal value = new BigDecimal(node.asString());
			return value.compareTo(BigDecimal.ZERO) > 0 ? value : null;
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}
}
