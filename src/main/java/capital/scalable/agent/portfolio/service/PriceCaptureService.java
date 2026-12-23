package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;

import org.bson.types.Decimal128;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.LiveSettings;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.entity.PriceHourEntity;
import capital.scalable.agent.portfolio.entity.PriceTickEntity;
import capital.scalable.agent.portfolio.model.PriceBar;
import capital.scalable.agent.portfolio.repository.PriceHistoryRepository;
import capital.scalable.agent.portfolio.repository.PriceHourRepository;
import capital.scalable.agent.portfolio.repository.PriceTickRepository;
import capital.scalable.agent.schedule.service.MarketHoursService;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Writes the day's price bar from what a monitor cycle already saw.
 *
 * <p>Costs no broker call. The cycle's holdings and watchlist reads carry every price it needs, and
 * this only stops them being discarded — which is what lets a report answer change-over-time
 * without one quote call per name.
 *
 * <p>The close is <em>the last price observed inside that day's market session</em>, enforced here
 * rather than assumed from the schedule.
 *
 * <p>Cycles reach this from more than the cron: {@code monitor_run_cycle} is callable at any hour, a
 * boot tick fires on every restart, and a forced cycle bypasses the breaker. Any of those at two in
 * the morning would otherwise overwrite the previous session's close.
 *
 * <p>Gating per observation instead means the rule survives a cadence change: polling faster or
 * slower moves only how precise the recorded prices are, never which one counts as the close.
 */
@Slf4j
@Service
public class PriceCaptureService {

	/**
	 * How far back to look for the preceding trading day. A long weekend plus a holiday is the
	 * realistic worst case; this is a termination bound, not a tunable, so it lives here.
	 */
	private static final int PRECEDING_DAY_LOOKBACK = 10;

	private final PriceHistoryRepository history;

	private final PriceTickRepository ticks;

	private final PriceHourRepository hourly;

	private final PriceAnomalyService anomalies;

	private final MarketHoursService hours;

	private final ZoneId localZone;

	/** Read at each capture, so switching capture off applies to the next cycle. */
	private final Supplier<PriceProperties> properties;

	@Autowired
	public PriceCaptureService(PriceHistoryRepository history, PriceTickRepository ticks,
			PriceHourRepository hourly, PriceAnomalyService anomalies, MarketHoursService hours,
			ZoneId localZone, LiveSettings settings) {
		this(history, ticks, hourly, anomalies, hours, localZone, () -> settings.get(PriceProperties.class));
	}

	/** Fixed values, for a test. */
	public PriceCaptureService(PriceHistoryRepository history, PriceTickRepository ticks,
			PriceHourRepository hourly, PriceAnomalyService anomalies, MarketHoursService hours,
			ZoneId localZone, PriceProperties properties) {
		this(history, ticks, hourly, anomalies, hours, localZone, () -> properties);
	}

	private PriceCaptureService(PriceHistoryRepository history, PriceTickRepository ticks,
			PriceHourRepository hourly, PriceAnomalyService anomalies, MarketHoursService hours,
			ZoneId localZone, Supplier<PriceProperties> properties) {
		this.history = history;
		this.ticks = ticks;
		this.hourly = hourly;
		this.anomalies = anomalies;
		this.hours = hours;
		this.localZone = localZone;
		this.properties = properties;
	}

	/**
	 * Folds one cycle's prices into today's bars.
	 *
	 * @param at the instant the cycle observed, which decides both the session and the civil day
	 * @return how many instruments were recorded; zero when the observation falls outside a session
	 */
	public int capture(List<Holding> holdings, List<WatchItem> watchlist, Instant at) {
		MarketHoursService.Decision session = this.hours.decide(at);
		if (!session.shouldRun()) {
			// Nothing written, and nothing already written for today disturbed — an out-of-session
			// price is not a close, whatever caused the cycle that produced it.
			log.debug("Price capture skipped: {}", session.reason());
			return 0;
		}

		// The civil date in the market's zone, never the raw instant's UTC date. An observation at
		// 22:30Z is 00:30 the next day in Berlin, and filing it under the UTC date would shift the
		// whole series by one row — silently, and in a way every window then inherits.
		LocalDate today = LocalDate.ofInstant(at, this.localZone);

		List<Priced> priced = priced(holdings, watchlist);
		if (priced.isEmpty()) {
			return 0;
		}

		Map<String, PriceBar> previous = previousCloses(priced, today);

		List<PriceHistoryRepository.Observation> observations = new ArrayList<>();
		for (Priced one : priced) {
			BigDecimal previousClose = Optional.ofNullable(previous.get(one.isin()))
					.map(PriceBar::close)
					.orElse(null);
			observations.add(this.anomalies.classify(previousClose, one.price())
					.map(found -> new PriceHistoryRepository.Observation(one.isin(), one.price(),
							one.currency(), found.anomaly(), found.ratio()))
					.orElseGet(() -> new PriceHistoryRepository.Observation(one.isin(), one.price(),
							one.currency())));
		}

		this.history.capture(observations, today, at);
		keepTick(priced, at);
		return observations.size();
	}

	/** After the day's bars and apart from them: a chart's missing minute must not cost a close. */
	private void keepTick(List<Priced> priced, Instant at) {
		try {
			Map<String, Decimal128> prices = priced.stream()
					.collect(Collectors.toMap(Priced::isin, one -> new Decimal128(one.price())));
			this.ticks.save(new PriceTickEntity(at.toString(), at, prices));
			String hour = at.truncatedTo(ChronoUnit.HOURS).toString();
			// A name whose quote went stale within the hour keeps the last price it had in it.
			Map<String, Decimal128> last = new HashMap<>(this.hourly.findById(hour).map(PriceHourEntity::prices)
					.orElse(Map.of()));
			last.putAll(prices);
			this.hourly.save(new PriceHourEntity(hour, at, last));
		}
		catch (RuntimeException ex) {
			log.warn("This cycle's prices were not kept for the short charts: {}", ex.getMessage());
		}
	}

	/** One instrument's price for this cycle, with where it came from already forgotten. */
	private record Priced(String isin, BigDecimal price, String currency) {
	}

	/**
	 * The priced, fresh instruments this cycle saw — held and watched alike.
	 *
	 * <p>A stale quote is skipped rather than stored: it is a frozen number that unfreezes in one
	 * jump, and recording it as a close would manufacture an overnight gap that never happened.
	 * An unpriced instrument has nothing to record at all.
	 */
	private static List<Priced> priced(List<Holding> holdings, List<WatchItem> watchlist) {
		List<Priced> out = new ArrayList<>();
		Set<String> taken = new HashSet<>();
		for (Holding held : holdings) {
			if (!held.staleQuote() && positive(held.price()) && taken.add(held.isin())) {
				out.add(new Priced(held.isin(), held.price(), held.currency()));
			}
		}
		// A held-and-watched name contributes one bar, the holding's. Both reads carry a price
		// and they can disagree by a tick; writing both made the stored close whichever landed
		// last, a coin toss the day-change column then reported.
		for (WatchItem watched : watchlist) {
			if (!watched.staleQuote() && positive(watched.price()) && taken.add(watched.isin())) {
				out.add(new Priced(watched.isin(), watched.price(), watched.currency()));
			}
		}
		return out;
	}

	/**
	 * The preceding trading day's bars, in one read.
	 *
	 * <p>Deliberately that day and no earlier. A gap is judged against a single-day threshold, so
	 * comparing today against a row from last week would read a week of drift as one night's move —
	 * and the absence of that day's row is itself the answer: not comparable, so not classified.
	 */
	private Map<String, PriceBar> previousCloses(List<Priced> priced, LocalDate today) {
		Optional<LocalDate> preceding = this.hours.previousTradingDay(today, PRECEDING_DAY_LOOKBACK);
		if (preceding.isEmpty()) {
			return Map.of();
		}
		return this.history.on(priced.stream().map(Priced::isin).distinct().toList(),
				preceding.get());
	}

	private static boolean positive(BigDecimal value) {
		return Objects.nonNull(value) && value.compareTo(BigDecimal.ZERO) > 0;
	}
}
