package capital.scalable.agent.activity.service;

import java.time.Clock;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.repository.ActivityEventRepository;

/**
 * Records what happened to the account. A record that fails is logged and dropped: the history
 * must never be why a sign-in or a sign-out fails.
 */
@Slf4j
public class ActivityService {

	private final ActivityEventRepository events;

	private final Clock clock;

	public ActivityService(ActivityEventRepository events, Clock clock) {
		this.events = events;
		this.clock = clock;
	}

	public void record(Kind kind, String summary, String by) {
		try {
			this.events.save(new ActivityEventEntity(UUID.randomUUID().toString(), this.clock.instant(),
					kind, summary, by));
		}
		catch (RuntimeException ex) {
			log.warn("Activity not recorded ({}): {}", kind, ex.getClass().getSimpleName());
		}
	}
}
