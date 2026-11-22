package capital.scalable.agent.portfolio.service;

import java.util.List;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.config.PriceProperties;
import capital.scalable.agent.config.repository.InstrumentRepository;
import capital.scalable.agent.config.entity.InstrumentEntity;
import capital.scalable.agent.config.LiveSettings;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import java.util.Objects;

/**
 * Gives a newly followed name its history, without anyone asking.
 *
 * <p>The seed tool covers the first bulk run. This covers the case after it: a name added to the
 * watchlist next month starts with nothing behind it, and every long window reads as unavailable
 * until enough days accumulate — for the one-year column, a year.
 *
 * <p>A few names per pass, deliberately. This rides the trade-history tick, which shares the one
 * scheduler thread with the monitor, so a pass that worked the whole list would stall a cycle and
 * the price capture inside it. Whatever is left waits for the next tick; nothing is urgent here.
 */
@Slf4j
@Service
public class PriceTopUpService {

	private final PriceBackfillService backfill;

	private final InstrumentRepository instruments;

	/** Read at each top-up, so a changed batch or timeframe applies to the next one. */
	private final Supplier<PriceProperties> properties;

	private final String currency;

	@Autowired
	public PriceTopUpService(PriceBackfillService backfill, InstrumentRepository instruments,
			LiveSettings settings,
			@Value("${agent.currency:EUR}")
			String currency) {
		this(backfill, instruments, () -> settings.get(PriceProperties.class), currency);
	}

	/** Fixed values, for a test. */
	public PriceTopUpService(PriceBackfillService backfill, InstrumentRepository instruments,
			PriceProperties properties, String currency) {
		this(backfill, instruments, () -> properties, currency);
	}

	private PriceTopUpService(PriceBackfillService backfill, InstrumentRepository instruments,
			Supplier<PriceProperties> properties, String currency) {
		// A timeframe outside the daily set has no span, so every window is zero days wide and
		// every instrument reads as covered — backfill would stop silently. Fail the launch; a
		// later change is refused by PriceProperties' own check before it is synced.
		String timeframe = properties.get().backfillTimeframe();
		if (!PriceBackfillService.isDailyTimeframe(timeframe)) {
			throw new IllegalStateException("agent.prices.backfill-timeframe is \"" + timeframe
					+ "\"; it must be one of " + PriceBackfillService.dailyTimeframes()
					+ " — only those return one point per trading day.");
		}
		this.backfill = backfill;
		this.instruments = instruments;
		this.properties = properties;
		this.currency = currency;
	}

	/**
	 * Seeds at most one batch of names whose history does not reach back far enough.
	 *
	 * <p>Candidates come from the instrument table rather than a broker read: this runs on a
	 * schedule, and asking the account who is followed would put a snapshot on every tick.
	 *
	 * <p>Never throws. A top-up is the least urgent thing the tick does, and a failure here must
	 * not cost the sync that preceded it.
	 */
	public void run() {
		int batch = this.properties.get().backfillBatch();
		String timeframe = this.properties.get().backfillTimeframe();
		if (batch <= 0) {
			return;
		}
		try {
			List<String> known = this.instruments.all().stream()
					.map(InstrumentEntity::isin)
					.filter(Objects::nonNull)
					.toList();
			// Decided in one read. Asked per name this is a round trip each, on a shared thread.
			List<String> needing = this.backfill.needing(known, timeframe);
			if (needing.isEmpty()) {
				return;
			}
			log.info("Price top-up: {} instrument(s) lack history; seeding up to {}.",
					needing.size(), batch);
			// Forced because needing() has just decided exactly this, one line above. Left
			// unforced, seed() runs the same aggregation a second time and can only reach the
			// same answer — two sorts of the whole store per tick, on the monitor's thread.
			PriceBackfillService.Seeded seeded = this.backfill
					.seed(needing, timeframe, this.currency, true, batch);
			if (seeded.daysWritten() > 0 || seeded.failed() > 0) {
				log.info("Price top-up: {} instrument(s), {} day(s) written, {} failed.",
						seeded.instruments(), seeded.daysWritten(), seeded.failed());
			}
		}
		catch (RuntimeException ex) {
			log.warn("Price top-up skipped: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}
}
