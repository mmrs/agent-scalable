package capital.scalable.agent.health.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import capital.scalable.agent.broker.entity.SessionSightingEntity;
import capital.scalable.agent.config.SessionExpiryProperties;

/**
 * The broker sign-in as the agent last recorded it, read from the database. Asks the broker
 * nothing, so the dates are estimates from when the agent first saw the session.
 */
public class SessionStatusService {

	/**
	 * The newest sign-in seen, its estimated end and its reminder; ended once past its end or once
	 * the session file no longer holds it. The mode is as the file declared it, null before it was read.
	 */
	public record Status(Instant signedInAt, Instant endsAt, Instant reminderAt, Instant remindedAt,
			boolean ended, Instant endedAt, String mode, Boolean readOnly) {
	}

	private final MongoTemplate mongo;

	private final Supplier<SessionExpiryProperties> expiry;

	private final Clock clock;

	public SessionStatusService(MongoTemplate mongo, Supplier<SessionExpiryProperties> expiry,
			Clock clock) {
		this.mongo = mongo;
		this.expiry = expiry;
		this.clock = clock;
	}

	/** Empty until a sign-in has been seen. */
	public Optional<Status> current() {
		Document newest = this.mongo.findOne(new Query().with(Sort.by(Sort.Direction.DESC, "firstSeenAt")),
				Document.class, SessionSightingEntity.COLLECTION);
		if (Objects.isNull(newest) || !(newest.get("firstSeenAt") instanceof java.util.Date seen)) {
			return Optional.empty();
		}
		Instant signedIn = seen.toInstant();
		SessionExpiryProperties properties = this.expiry.get();
		Instant ends = signedIn.plus(properties.lifetime());
		Instant reminded = newest.get("remindedAt") instanceof java.util.Date at ? at.toInstant() : null;
		Instant endedAt = newest.get("endedAt") instanceof java.util.Date at ? at.toInstant() : null;
		return Optional.of(new Status(signedIn, ends, ends.minus(properties.remindBefore()), reminded,
				Objects.nonNull(endedAt) || !this.clock.instant().isBefore(ends), endedAt,
				newest.getString("mode"), newest.getBoolean("readOnly")));
	}
}
