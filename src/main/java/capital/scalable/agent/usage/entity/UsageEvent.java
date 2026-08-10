package capital.scalable.agent.usage.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One outbound call, as stored.
 *
 * <p>The indexes are declared here on the entity and <em>applied</em> by an {@code M00N}
 * migration resolving these annotations — the salesforce-mediator convention: the declaration
 * has one home, and the changelog records when it reached the database. The TTL window is not a
 * literal: it is read from {@code agent.usage.retention} through the placeholder, so
 * configuration stays the single source of a threshold.
 *
 * <p>This is the one collection that may expire. Durable state (alert, cycle, extreme) carries
 * no TTL ever — {@code NoTtlOnDurableStateTest} holds that line.
 */
@Document(collection = "usage_events")
@CompoundIndex(name = "usage_events_day_kind", def = "{'day': 1, 'kind': 1}")
public record UsageEvent(

		@Id String id,

		String day,

		String kind,

		String command,

		String feature,

		@Indexed(name = "usage_events_ttl", expireAfter = "${agent.usage.retention}")
		Instant recordedAt,

		Long tokensIn,

		Long tokensOut,

		Long cacheReadTokens,

		Long cacheWriteTokens,

		Double costUsd) {
}
