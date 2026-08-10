package capital.scalable.agent.schedule;

import java.time.Clock;
import java.util.List;

import capital.scalable.agent.chat.AlertDelivery;
import capital.scalable.agent.portfolio.PortfolioService;
import capital.scalable.agent.store.StoreUnavailableException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the monitor on a schedule, in this process.
 *
 * <p>This is what replaces cron, a crontab entry, a pidfile and the four hundred lines that
 * managed them. The interval comes from configuration; nothing about timing lives outside the
 * application.
 *
 * <p>A cycle that fails must not stop the schedule — the next one may well succeed, and a
 * scheduler whose task throws stops rescheduling it entirely, which would silently end monitoring
 * with no indication beyond an absence of alerts.
 */
public class MonitorSchedule {

	private static final Logger log = LoggerFactory.getLogger(MonitorSchedule.class);

	private final MonitorCycle cycle;

	private final PortfolioService portfolio;

	private final AlertDelivery delivery;

	private final Clock clock;

	private final MonitorHealth health = new MonitorHealth();

	/** Optional: absent in tests that do not care about the journal, and in fixture runs. */
	private capital.scalable.agent.reports.AlertArchive journal;

	public void setJournal(capital.scalable.agent.reports.AlertArchive journal) {
		this.journal = journal;
	}

	public MonitorSchedule(MonitorCycle cycle, PortfolioService portfolio, AlertDelivery delivery,
			Clock clock) {
		this.cycle = cycle;
		this.portfolio = portfolio;
		this.delivery = delivery;
		this.clock = clock;
	}

	// Interval from configuration; nothing about timing lives outside the application.
	@Scheduled(fixedRateString = "${agent.monitor.interval}")
	public void runScheduledCycle() {
		try {
			MonitorCycle.Outcome outcome = runOnce(false);
			// Only a cycle that actually ran is evidence of health. A skipped one read the
			// calendar and nothing else, so treating it as recovery would clear the alarm every
			// weekend while a dead session stayed dead — the same mistake as recording a skipped
			// cycle as a completed one.
			if (outcome.ran()) {
				this.health.observeSuccess().ifPresent(this.delivery::notifyOperational);
			}
		}
		catch (StoreUnavailableException ex) {
			// Loud, but not fatal to the schedule. Nothing was sent, so nothing is duplicated
			// when the store returns.
			log.error("Monitor cycle stopped: {}", ex.getMessage());
			this.health.observeFailure("state store unavailable: " + ex.getMessage())
					.ifPresent(this.delivery::notifyOperational);
		}
		catch (RuntimeException ex) {
			// A throwing scheduled task is never rescheduled, which would end monitoring with no
			// signal beyond an absence of alerts.
			log.error("Monitor cycle failed", ex);
			// ...and a log file is not a signal to the person whose account this is.
			this.health.observeFailure(ex.getMessage())
					.ifPresent(this.delivery::notifyOperational);
		}
	}

	/**
	 * One cycle, also used by an explicit manual run.
	 *
	 * <p>Synchronised because the scheduler is not the only caller. `run_monitor_cycle` reaches
	 * this directly from an MCP host, so a manual trigger during a scheduled tick ran two cycles at
	 * once — and the journal is read-modify-persist, so the second commit overwrites the first and
	 * every holding the lost cycle alerted on alerts again next time.
	 *
	 * <p>`scheduleAtFixedRate` already serialises the task against itself, which is what
	 * {@code NoOverlapTest} covers; that guarantee says nothing about a second caller. The Python
	 * agent takes an exclusive lock on both of its entry points for the same reason.
	 */
	/** Written after delivery, so a journal failure can never cost an alert. */
	private void writeJournal(List<capital.scalable.agent.schedule.Announcement> announcements,
			List<capital.scalable.agent.engine.WatchBand.Move> moves,
			PortfolioService.Snapshot snapshot, long missed) {
		if (this.journal != null) {
			this.journal.append(java.time.LocalDateTime.now(this.clock), announcements, moves,
					snapshot.currency(), String.valueOf(snapshot.sessionMode()), gapNote(missed));
		}
	}

	/**
	 * Why several alerts arrived together.
	 *
	 * <p>Readings are compared against the last completed cycle, so after an outage everything that
	 * drifted past its band speaks at once. Without this line the burst reads as the market having
	 * moved this minute, which is the one misreading the journal exists to prevent.
	 */
	private static String gapNote(long missed) {
		return missed > 0
				? missed + " cycle(s) were missed during market hours before this one."
				: null;
	}

	public synchronized MonitorCycle.Outcome runOnce(boolean force) {
		// Asked before the snapshot, not after. The snapshot reads a real account, so the old
		// order did four broker reads a minute across a closed weekend — and a locked screen
		// while it did turned into a failure alarm, because the Secure Enclave refuses to sign
		// for a locked session.
		MonitorCycle.Outcome closed = this.cycle.skipIfClosed(this.clock.instant(), force);
		if (closed != null) {
			log.debug("Cycle skipped: {}", closed.reason());
			return closed;
		}

		PortfolioService.Snapshot snapshot = this.portfolio.snapshot();

		// Collected across both callbacks and written once. The cycle announces verdicts and
		// watchlist moves through separate consumers, and journalling from each produced two
		// timestamped sections for a single cycle — which reads back as two events.
		List<capital.scalable.agent.schedule.Announcement> announced = new java.util.ArrayList<>();
		List<capital.scalable.agent.engine.WatchBand.Move> moved = new java.util.ArrayList<>();

		MonitorCycle.Outcome outcome = this.cycle.run(this.clock.instant(), snapshot.holdings(),
				snapshot.watchlist(),
				announcements -> {
					this.delivery.deliver(announcements);
					announced.addAll(announcements);
				},
				moves -> {
					this.delivery.deliverMoves(moves);
					moved.addAll(moves);
				},
				force);

		writeJournal(announced, moved, snapshot, outcome.missed());

		if (outcome.missed() > 0) {
			// Detected by comparing the last recorded run against now — the machine cannot
			// observe its own suspension.
			log.warn("{} cycle(s) were missed since the last run", outcome.missed());
		}
		if (outcome.watchMoves() > 0) {
			log.info("{} watchlist name(s) moved past their band", outcome.watchMoves());
		}
		if (!outcome.ran()) {
			log.debug("Cycle skipped: {}", outcome.reason());
		}
		return outcome;
	}

	/** For a health endpoint: what the last run did. */
	public List<String> describe(MonitorCycle.Outcome outcome) {
		return List.of("ran=" + outcome.ran(), "reason=" + outcome.reason(),
				"evaluated=" + outcome.evaluated(), "alerted=" + outcome.alerted(),
				"missed=" + outcome.missed());
	}
}
