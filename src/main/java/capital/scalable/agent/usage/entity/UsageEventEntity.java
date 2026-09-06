package capital.scalable.agent.usage.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One outbound call, as stored.
 *
 * <p>Indexes are declared here and <em>applied</em> by an {@code M00N} migration resolving these
 * annotations, so the declaration has one home and the changelog records when it reached the database.
 * The TTL window reads {@code agent.usage.retention} rather than being a literal.
 *
 * <p>One of the two collections that may expire, with {@code chat_audit}. Durable state (alert,
 * cycle, extreme) carries no TTL ever — {@code NoTtlOnDurableStateTest} holds that line.
 */
@Document(collection = "usage_events")
@CompoundIndex(name = "usage_events_day_kind", def = "{'day': 1, 'kind': 1}")
public record UsageEventEntity(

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

		Long thinkingTokens,

		Double costUsd) {
}
