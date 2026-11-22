package capital.scalable.agent.broker.repository;

import java.util.Optional;

import capital.scalable.agent.broker.entity.SessionSightingEntity;

/**
 * When each broker sign-in was first seen. Durable, so a restart neither resets the countdown
 * nor repeats a reminder.
 */
public interface SessionSightingRepository {

	/** Empty when this sign-in has not been seen before. */
	Optional<SessionSightingEntity> find(String fingerprint);

	/** The sign-in seen last, if any. */
	Optional<SessionSightingEntity> newest();

	void save(SessionSightingEntity sighting);
}
