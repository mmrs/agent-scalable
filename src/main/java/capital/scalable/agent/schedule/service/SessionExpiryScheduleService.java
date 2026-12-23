package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

import capital.scalable.agent.broker.entity.SessionSightingEntity;
import capital.scalable.agent.broker.repository.SessionSightingRepository;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.chat.service.AlertDeliveryService;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * Watches the broker session's end and pushes what {@link SessionExpiryService} decides to say.
 *
 * <p>Reads the session file through {@link SessionFileModeService} only, and starts no process:
 * the reminder invites the user to sign in, and never signs in itself (rule 2).
 */
@Slf4j
@RequiredArgsConstructor
public class SessionExpiryScheduleService {

	private final SessionFileModeService sessionFile;

	private final SessionSightingRepository sightings;

	private final SessionExpiryService decisions;

	private final AlertDeliveryService delivery;

	private final Clock clock;

	@Scheduled(cron = "${agent.broker.session-expiry.cron}")
	@SchedulerLock(name = "session-expiry-tick")
	public void tick() {
		try {
			observe();
		}
		catch (RuntimeException ex) {
			// A throwing scheduled task is never rescheduled.
			log.error("Session expiry check failed", ex);
		}
	}

	/**
	 * One observation. Returns what was sent, so a test can read what would arrive.
	 *
	 * @return the message delivered, or empty when there was nothing new to say
	 */
	public Optional<String> observe() {
		SessionFileModeService.SignIn signIn = this.sessionFile.signIn();
		String fingerprint = signIn.fingerprint();
		SessionSightingEntity stored = fingerprint.isEmpty() ? null
				: this.sightings.find(fingerprint).orElse(null);
		SessionExpiryService.Outcome outcome =
				this.decisions.observe(fingerprint, stored, this.clock.instant());
		SessionSightingEntity save = outcome.save();
		String warning = null;
		if (fingerprint.isEmpty()) {
			// Written once per sign-in, so the Session page can say it ended rather than count on.
			save = this.sightings.newest().filter(newest -> Objects.isNull(newest.endedAt()))
					.map(newest -> newest.ended(this.clock.instant())).orElse(null);
		}
		else {
			// What the sign-in declared, kept beside it: a sign-in from a terminal may not be read-only.
			SessionSightingEntity base = Objects.nonNull(save) ? save : stored;
			String mode = signIn.mode();
			boolean readOnly = SessionModeDetectorService.declaresReadOnly(mode);
			if (Objects.nonNull(base) && (!mode.equals(base.mode()) || !Objects.equals(readOnly, base.readOnly())
					|| Objects.nonNull(base.endedAt()))) {
				// Told once, when the sign-in is first found not read-only.
				if (!readOnly && !Boolean.FALSE.equals(base.readOnly())) {
					warning = SessionExpiryService.notReadOnlyMessage();
				}
				save = base.declared(mode, readOnly);
			}
		}
		if (Objects.nonNull(save)) {
			this.sightings.save(save);
		}
		Optional<String> message = Optional.ofNullable(Objects.isNull(warning) ? outcome.message()
				: Objects.isNull(outcome.message()) ? warning : outcome.message() + "\n\n" + warning);
		message.ifPresent(text -> {
			if (this.delivery.notifyOperationalHtml(text).sent() == 0) {
				// Marked as told already, like the power warning: an undelivered reminder is not
				// retried every tick.
				log.warn("Session expiry notice was not delivered: {}", text);
			}
		});
		return message;
	}
}
