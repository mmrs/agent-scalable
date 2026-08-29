package capital.scalable.agent.schedule.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.reminders.service.ReminderEvaluationService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Asks every minute which reminders are owed.
 *
 * <p>Ticks and decides rather than scheduling ahead, as the digest and the calendar sweep do.
 * A timer restarts with the process: it either re-fires work already done, or drifts past work
 * owed while it was gone.
 *
 * <p>Its own ticker, not a step inside the digest pass. A digest failure would take reminders
 * down with it, and sharing its lock would let an instance holding one for a digest it is not
 * sending block reminders it would have.
 *
 * <p>The fifth {@code @Scheduled} method, so {@code task.scheduling.pool.size} rises with it.
 *
 * <p>On 21.08.2026 the monitor queued behind the trade-history sync on a shared pool and missed 18
 * cycles. {@code SchedulerHasAThreadPerJobTest} fails the build rather than let that recur.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "agent.reminders.enabled", havingValue = "true",
		matchIfMissing = true)
@RequiredArgsConstructor
public class ReminderScheduleService {

	private final ReminderEvaluationService evaluation;

	@Scheduled(cron = "${agent.reminders.cron}")
	// The global agent.schedule.lock-at-most-for is the one lock policy; a per-ticker
	// override is possible via the annotation, and deliberately not pre-wired.
	@SchedulerLock(name = "reminder-evaluation")
	public void evaluate() {
		try {
			ReminderEvaluationService.Pass pass = this.evaluation.evaluate();
			if (pass.delivered() > 0 || pass.missed() > 0) {
				log.info("Reminders: {} delivered, {} missed.", pass.delivered(), pass.missed());
			}
		}
		catch (RuntimeException ex) {
			// Swallowed at the boundary, as every other ticker does: an exception escaping a
			// scheduled method cancels nothing here, but it does bury the reason.
			log.error("Reminder evaluation failed.", ex);
		}
	}
}
