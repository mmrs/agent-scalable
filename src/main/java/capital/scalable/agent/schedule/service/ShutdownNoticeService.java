package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.model.PowerSource;
import capital.scalable.agent.platform.model.RunningJar;
import capital.scalable.agent.platform.service.PowerSourceService;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Says, once, that the agent is going down — the counterpart to the deploy notice.
 *
 * <p>What it buys is the end of an ambiguity: silence after an ON BATTERY warning could be the
 * host powering off on schedule or the process dying, and those want different reactions. It
 * cannot cover a SIGKILL, an OOM or a pulled plug, so silence still means something went wrong.
 *
 * <p>{@code ContextClosedEvent} rather than {@code @PreDestroy}: it fires before any singleton is
 * destroyed, so the Telegram client is certain to be alive. A destruction callback depends on
 * bean ordering to still have one.
 */
@Slf4j
@Service
@Profile("prod")
@RequiredArgsConstructor
public class ShutdownNoticeService {

	private final AlertDeliveryService delivery;

	private final PowerSourceService power;

	private final Clock clock;

	private final ActivityService activity;

	/** Null when the context never became ready, which is a failed boot rather than a run. */
	private Instant readyAt;

	@EventListener(ApplicationReadyEvent.class)
	public void recordStart() {
		this.readyAt = this.clock.instant();
		String jar = RunningJar.name();
		this.activity.record(Kind.STARTED, "Agent started on " + (jar.isEmpty() ? "the build tree" : jar),
				"system");
	}

	/**
	 * Returns the text as well as sending it, so a test can read what would arrive.
	 *
	 * <p>Never throws, and bounded by {@code agent.chat.reply-timeout}: a text send does not retry,
	 * so this costs one attempt. A notice that hung here would be killed by systemd mid-stop and
	 * turn a clean shutdown into a failed one.
	 */
	@EventListener(ContextClosedEvent.class)
	public String announce() {
		String text = compose(uptime(), reading());
		try {
			if (this.delivery.notifyOperational(text).sent() == 0) {
				log.info("Shutdown notice was not delivered; stopping regardless.");
			}
		}
		catch (RuntimeException ex) {
			// Contained for the same reason the start-up notice is: a message that could not be
			// sent must not turn a stop into a failure.
			log.warn("Shutdown notice failed: {}", ex.getMessage());
		}
		// After the notice, never before it: a slow database must not cost the stop its 🛑.
		this.activity.record(Kind.STOPPED, "Agent stopped", "system");
		return text;
	}

	private Duration uptime() {
		return Objects.isNull(this.readyAt) ? null
				: Duration.between(this.readyAt, this.clock.instant());
	}

	/** A reading that throws must not stop the notice; the host state is the optional half. */
	private PowerReading reading() {
		try {
			return this.power.read();
		}
		catch (RuntimeException ex) {
			return PowerReading.unknown();
		}
	}

	/**
	 * States the two things it can actually know and infers nothing from them.
	 *
	 * <p>The host being on battery all but names the main-power shutdown as the cause, but the
	 * agent is never told why it was stopped — so the reading is given and the reader draws it.
	 *
	 * <p>Public so the pushed-message inventory in {@code safety/} sends the real text.
	 */
	public static String compose(Duration uptime, PowerReading reading) {
		StringBuilder text = new StringBuilder("🛑 AGENT STOPPING");
		if (Objects.nonNull(uptime)) {
			text.append(" — up ").append(humanise(uptime));
		}
		if (reading.source() != PowerSource.UNKNOWN) {
			text.append(" · host ")
					.append(reading.isOnMains() ? "on main power" : "on battery")
					.append(Objects.isNull(reading.battery()) ? "" : ", at " + reading.battery() + "%");
		}
		return text.append("\nNothing is monitored until it is back.").toString();
	}

	private static String humanise(Duration uptime) {
		long hours = uptime.toHours();
		long minutes = uptime.toMinutesPart();
		if (hours > 0) {
			return hours + "h " + minutes + "m";
		}
		return minutes < 1 ? "less than a minute" : minutes + "m";
	}
}
