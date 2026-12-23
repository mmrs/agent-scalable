package capital.scalable.agent.schedule.service;

import java.time.Clock;
import java.util.Optional;
import java.util.function.Supplier;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.config.PowerProperties;
import capital.scalable.agent.platform.model.PowerReading;
import capital.scalable.agent.platform.service.PowerSourceService;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Polls the host's power source and pushes what the state machine decides to say.
 *
 * <p>The sixth {@code @Scheduled} method, so {@code task.scheduling.pool.size} rises with it.
 *
 * <p>No {@code @SchedulerLock}, unlike every other ticker here: that lock is shared through the
 * database to stop two instances doing one job twice, and power is the host's own.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "agent.power.enabled", havingValue = "true", matchIfMissing = true)
public class PowerScheduleService {

	private final PowerSourceService source;

	private final AlertDeliveryService delivery;

	private final Clock clock;

	private final PowerHealthService health;

	public PowerScheduleService(PowerSourceService source, AlertDeliveryService delivery,
			Clock clock, Supplier<PowerProperties> properties) {
		this.source = source;
		this.delivery = delivery;
		this.clock = clock;
		// The deadline is protected and fixed at start; the delay before warning is live.
		this.health = new PowerHealthService(() -> properties.get().alertAfter(),
				properties.get().shutdownAfter());
	}

	@Scheduled(fixedDelayString = "${agent.power.poll}")
	public void tick() {
		observe();
	}

	/**
	 * Returns what was sent, so a test can read what would arrive — as the start-up notice does.
	 *
	 * @return the message delivered, or empty when this tick had nothing new to say
	 */
	public Optional<String> observe() {
		PowerReading reading = this.source.read();
		Optional<String> message = this.health.observe(reading, this.clock.instant());
		message.ifPresent(text -> {
			if (this.delivery.notifyOperational(text).sent() == 0) {
				// Owed again either way; a warning nobody received earns no all-clear meanwhile.
				log.warn("Power notice was not delivered: {}", text);
				if (reading.isOnMains()) {
					this.health.allClearNotDelivered(text);
				}
				else {
					this.health.warningNotDelivered();
				}
			}
		});
		return message;
	}
}
