package capital.scalable.agent.chat.repository;

import java.util.Optional;

/**
 * How far through the Telegram queue the agent has already answered.
 *
 * <p>Durable on purpose, and the one piece of chat state that has to be: Telegram redelivers an update
 * until a higher offset acknowledges it, so a forgotten offset means the next start answers up to a
 * day of old questions at once — each one a real model call the user cannot stop mid-flight.
 */
public interface ChatOffsetRepository {

	/**
	 * The next update id to request.
	 *
	 * <p>Empty means the stored value could not be read, which is different from there being none. Never
	 * having stored one is answered with zero, since a fresh install has no backlog to skip; an unreadable
	 * one means the true position is unknown, and the caller skips what is queued rather than replaying.
	 */
	Optional<Long> read();

	void write(long offset);
}
