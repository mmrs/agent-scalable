package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.portfolio.service.PortfolioService;
import capital.scalable.agent.portfolio.service.AccountValueCaptureService;
import capital.scalable.agent.portfolio.service.PositionCaptureService;
import capital.scalable.agent.portfolio.service.PriceCaptureService;
import capital.scalable.agent.reports.service.AlertArchiveService;
import capital.scalable.agent.schedule.exception.StoreUnavailableException;
import capital.scalable.agent.schedule.model.Announcement;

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
@Slf4j
@RequiredArgsConstructor
public class MonitorScheduleService {

	private final MonitorCycleService cycle;

	private final PortfolioService portfolio;

	private final AlertDeliveryService delivery;

	private final Clock clock;

	private final RateLimitBreakerService breaker;

	private final MonitorHealthService health = new MonitorHealthService();

	/** Optional: absent in tests that do not care about the journal, and in fixture runs. */
	private AlertArchiveService journal;

	public void setJournal(AlertArchiveService journal) {
		this.journal = journal;
	}

	/** Optional, exactly as the journal is: unset, a cycle simply records no price bar. */
	private PriceCaptureService prices;

	public void setPrices(PriceCaptureService prices) {
		this.prices = prices;
	}

	/** Optional, as the price bars are: unset, a cycle keeps no account value. */
	private AccountValueCaptureService accountValue;

	public void setAccountValue(AccountValueCaptureService accountValue) {
		this.accountValue = accountValue;
	}

	/** Optional, as the price bars are: unset, a cycle keeps no positions. */
	private PositionCaptureService positions;

	public void setPositions(PositionCaptureService positions) {
		this.positions = positions;
	}

	/** The cycle's holdings as the broker gave them, kept for readers that must not ask the broker. */
	private void capturePositions(PortfolioService.Snapshot snapshot) {
		if (Objects.isNull(this.positions)) {
			return;
		}
		try {
			this.positions.capture(snapshot.holdings(), snapshot.issues().isEmpty(), this.clock.instant());
		}
		catch (RuntimeException ex) {
			log.warn("Position capture skipped: {}", ex.getMessage());
		}
	}

	/** The day's total and cash, from the same snapshot the bars come from. */
	private void captureAccountValue(PortfolioService.Snapshot snapshot) {
		if (Objects.isNull(this.accountValue)) {
			return;
		}
		try {
			this.accountValue.capture(snapshot.currency(), snapshot.totalValue(), snapshot.cash(),
					this.clock.instant());
		}
		catch (RuntimeException ex) {
			log.warn("Account value capture skipped: {}", ex.getMessage());
		}
	}

	/**
	 * Keeps the day's price bar from the snapshot this cycle already paid for.
	 *
	 * <p>Never allowed to fail the cycle. Alerts are the reason the monitor exists and the store is
	 * a by-product of it; a database hiccup must cost a row of history, not a delivery.
	 */
	private void capturePrices(PortfolioService.Snapshot snapshot) {
		if (Objects.isNull(this.prices)) {
			return;
		}
		try {
			this.prices.capture(snapshot.holdings(), snapshot.watchlist(), this.clock.instant());
		}
		catch (RuntimeException ex) {
			log.warn("Price capture skipped: {}", ex.getMessage());
		}
	}

	// Cron from configuration, clock-aligned so the next run reads off a wall clock; the zone
	// is the scheduler's own — see ScheduleConfiguration#schedulerZone.
	@Scheduled(cron = "${agent.monitor.cron}")
	// The global agent.schedule.lock-at-most-for is the one lock policy; a per-ticker
	// override is possible via the annotation, and deliberately not pre-wired.
	@SchedulerLock(name = "monitor-cycle")
	public void runScheduledCycle() {
		try {
			MonitorCycleService.Outcome outcome = runOnce(false);
			// Only a cycle that actually ran is evidence of health. A skipped one read the calendar
			// and nothing else, so treating it as recovery would clear the alarm every weekend while
			// a dead session stayed dead.
			if (outcome.ran()) {
				this.breaker.reset();   // it read the account, so the limit has evidently cleared
				this.health.observeSuccess().ifPresent(this.delivery::notifyOperational);
			}
		}
		catch (BrokerException.RateLimited ex) {
			// Caught ahead of the generic handler because the response differs: every other failure
			// is worth retrying next minute, and this one is made worse by it. The cool-off was
			// already started by whoever was refused; this reports it.
			log.warn("Rate limited; cycles pause for {}s", this.breaker.secondsRemaining());
			this.health.observeFailure(ex.getMessage())
					.ifPresent(this.delivery::notifyOperational);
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

	/** Written after delivery, so a journal failure can never cost an alert. */
	private void writeJournal(List<Announcement> announcements,
			List<WatchBandService.Move> moves,
			PortfolioService.Snapshot snapshot, long missed) {
		if (Objects.nonNull(this.journal)) {
			this.journal.append(LocalDateTime.now(this.clock), announcements, moves,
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

	/**
	 * One cycle, also used by an explicit manual run.
	 *
	 * <p>Synchronised because the scheduler is not the only caller. `monitor_run_cycle` reaches this
	 * directly from an MCP host, so a manual trigger during a scheduled tick ran two cycles at once — and
	 * the journal is read-modify-persist, so the lost cycle's alerts all fire again next time.
	 *
	 * <p>The schedule's ShedLock already serialises the scheduled tick against itself — including
	 * across two instances on one database; that guarantee says nothing about a second caller
	 * entering here directly. The Python agent locked both of its entry points for the same reason.
	 */
	public synchronized MonitorCycleService.Outcome runOnce(boolean force) {
		// Asked before the snapshot, not after. The snapshot reads a real account, so the old order did four
		// broker reads a minute across a closed weekend — and a locked screen while it did turned into a
		// failure alarm, because the Secure Enclave refuses to sign for a locked session.
		MonitorCycleService.Outcome closed = this.cycle.skipIfClosed(this.clock.instant(), force);
		if (Objects.nonNull(closed)) {
			log.debug("Cycle skipped: {}", closed.reason());
			return closed;
		}

		// Before the snapshot, for the same reason the calendar check is: a cycle that will not run
		// must not spend four broker reads discovering that — least of all while those refusals are
		// what is being waited out.
		//
		// `force` is a person asking once, which is not the hammering this exists to stop.
		if (!force && this.breaker.isOpen()) {
			MonitorCycleService.Outcome limited = this.cycle.skipFor(
					"rate limited; cycles resume in " + this.breaker.secondsRemaining() + "s",
					this.clock.instant());
			log.debug("Cycle skipped: {}", limited.reason());
			return limited;
		}

		// Tripped here rather than in the scheduled caller, because the scheduler is not the only
		// one who can be refused: `monitor_run_cycle` reaches this straight from an MCP host, and a
		// refusal there left the cool-off unaware and the next tick reading again.
		PortfolioService.Snapshot snapshot;
		try {
			snapshot = this.portfolio.snapshot();
		}
		catch (BrokerException.RateLimited ex) {
			this.breaker.trip();
			throw ex;   // the caller still reports it; this only records that it happened
		}

		// Straight off the snapshot, before any verdict is formed: the bar records what the market
		// showed, not what the agent decided about it. A muted instrument still has a price, and a
		// cycle that announces nothing still saw the day.
		capturePrices(snapshot);
		captureAccountValue(snapshot);
		capturePositions(snapshot);

		// Collected across both callbacks and written once. The cycle announces verdicts and
		// watchlist moves through separate consumers, and journalling from each produced two
		// timestamped sections for a single cycle — which reads back as two events.
		List<Announcement> announced = new ArrayList<>();
		List<WatchBandService.Move> moved = new ArrayList<>();

		MonitorCycleService.Outcome outcome = this.cycle.run(this.clock.instant(), snapshot.holdings(),
				snapshot.watchlist(), Set.copyOf(snapshot.unpricedIsins()),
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
	public List<String> describe(MonitorCycleService.Outcome outcome) {
		return List.of("ran=" + outcome.ran(), "reason=" + outcome.reason(),
				"evaluated=" + outcome.evaluated(), "alerted=" + outcome.alerted(),
				"missed=" + outcome.missed());
	}
}
