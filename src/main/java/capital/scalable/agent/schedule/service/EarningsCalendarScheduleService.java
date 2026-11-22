package capital.scalable.agent.schedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.EarningsProperties;
import capital.scalable.agent.market.repository.EarningsCalendarRepository;
import capital.scalable.agent.market.service.EarningsCalendarSweepService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Keeps the stored earnings calendar warm on its own clock, independent of whether anyone has
 * asked what reports next week.
 *
 * <p>The tool and the digest only ever read the store now, so how fresh an answer can be is
 * exactly how often this runs — the same relationship {@code TradeHistorySyncScheduleService} has
 * with the P&amp;L report.
 *
 * <p>Daily rather than per digest pass: dates move over weeks, so re-asking three times a day
 * pays three times for one answer.
 *
 * <p>What moves within a day is the actual EPS, and the near refresh inside each digest pass picks
 * that up — a few symbols rather than ninety.
 *
 * <p>Runs on the first tick after boot, deliberately: a fresh deployment has a cold calendar and
 * nothing to answer with until this has run once.
 *
 * <p>Under the same opt-out as the digest it feeds. Without that, turning earnings off would stop
 * the cards while still spending a daily sweep of the provider on a feature believed disabled.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "agent.earnings.enabled", havingValue = "true",
		matchIfMissing = true)
@RequiredArgsConstructor
public class EarningsCalendarScheduleService {

	private final EarningsCalendarSweepService sweep;

	/**
	 * Told, not just logged.
	 *
	 * <p>A name losing coverage is silent by nature — its earnings simply stop appearing — so the
	 * one moment it can be noticed is the sweep that first fails to fetch it.
	 */
	private final AlertDeliveryService delivery;

	private final EarningsCalendarRepository calendar;

	/** Read at each use, so a changed setting applies without a restart. */
	private final Supplier<EarningsProperties> settings;

	private final Clock clock;

	/**
	 * True when a full sweep already completed inside the configured interval.
	 *
	 * <p>A marker stamped ahead of now is not "swept very recently", it is untrustworthy — a clock
	 * step, or a hand edit. Left unguarded the negative elapsed time compares under any interval
	 * and every tick skips, so one bad timestamp stops sweeping until real time overtakes it.
	 *
	 * <p>Sweeping is the safe reading: it costs one pass and rewrites the marker with a sane time.
	 */
	private boolean sweptWithinInterval() {
		return this.calendar.readRefresh()
				.map(refresh -> {
					Duration elapsed = Duration.between(refresh.completedAt(),
							Instant.now(this.clock));
					return !elapsed.isNegative()
							&& elapsed.compareTo(this.settings.get().calendar().sweep()) < 0;
				})
				.orElse(false);
	}

	// Ticks often and decides here, the way the digest ticks against its list of slots. A timer
	// set to the interval itself restarts with the process: a deploy re-swept a calendar already
	// held, and guarding that timer instead let a restart push the next sweep nearly a day out.
	@Scheduled(cron = "${agent.earnings.calendar.cron}")
	// The global agent.schedule.lock-at-most-for is the one lock policy; a per-ticker
	// override is possible via the annotation, and deliberately not pre-wired.
	@SchedulerLock(name = "earnings-calendar-sweep")
	public void sweep() {
		try {
			// The rate clock restarts with the process, so every deploy would otherwise re-sweep
			// a calendar it already holds — five restarts in an afternoon cost ~400 requests that
			// bought nothing.
			//
			// Gated on the sweep interval rather than on staleness: a restart 30 hours after the
			// last run would pass a staleness check and then leave the calendar to go stale before
			// the next scheduled one. "Today's is already done" is the actual question.
			if (sweptWithinInterval()) {
				log.debug("Earnings calendar sweep skipped: the last one completed less than {} ago.",
						this.settings.get().calendar().sweep());
				return;
			}
			EarningsCalendarSweepService.Swept swept = this.sweep.sweep();
			// Only what changed. The standing refusals are a known plan limitation, and repeating
			// them daily would train the reader to ignore the message.
			this.delivery.deliverCoverageGap(swept.newlyFailed());
		}
		catch (RuntimeException ex) {
			// Broad on purpose, and never rethrown: a throwing scheduled task is never
			// rescheduled, which would freeze the calendar with no signal beyond answers slowly
			// ageing into "stale" — which is at least a signal, but only after the fact.
			log.warn("Earnings calendar sweep failed: {}: {}", ex.getClass().getSimpleName(),
					ex.getMessage());
		}
	}
}
