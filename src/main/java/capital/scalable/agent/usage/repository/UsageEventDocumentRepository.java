package capital.scalable.agent.usage.repository;

import java.util.Optional;

import capital.scalable.agent.usage.entity.UsageEventEntity;

import org.springframework.data.mongodb.repository.Aggregation;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code usage_events} collection, as Spring Data exposes it.
 */
public interface UsageEventDocumentRepository extends MongoRepository<UsageEventEntity, String> {

	long countByDayAndKind(String day, String kind);

	/**
	 * The day's figures summed in the database, or null when the day has no events.
	 *
	 * <p>The field names are spelled out because an annotation cannot reference
	 * {@code UsageRecorderService.FIGURES}; {@code MongoUsageEventRepositoryTest} pins the two lists
	 * against each other so they cannot drift silently.
	 */
	@Aggregation(pipeline = {
			"{ $match: { day: ?0 } }",
			"{ $group: { _id: null, tokensIn: { $sum: '$tokensIn' }, "
					+ "tokensOut: { $sum: '$tokensOut' }, "
					+ "cacheReadTokens: { $sum: '$cacheReadTokens' }, "
					+ "cacheWriteTokens: { $sum: '$cacheWriteTokens' }, "
					+ "costUsd: { $sum: '$costUsd' }, "
					+ "thinkingTokens: { $sum: '$thinkingTokens' }, "
					+ "unpricedModelCalls: { $sum: { $cond: [ { $and: [ { $eq: [ '$kind', 'API' ] }, "
					+ "{ $eq: [ { $ifNull: [ '$costUsd', null ] }, null ] } ] }, 1, 0 ] } } } }" })
	SummedFigures sumFor(String day);

	record SummedFigures(Long tokensIn, Long tokensOut, Long cacheReadTokens,
			Long cacheWriteTokens, Long thinkingTokens, Double costUsd,
			Long unpricedModelCalls) {
	}

	long countByKind(String kind);

	/** The same sum over every day still in the collection, or null when it is empty. */
	@Aggregation(pipeline = {
			"{ $group: { _id: null, tokensIn: { $sum: '$tokensIn' }, "
					+ "tokensOut: { $sum: '$tokensOut' }, "
					+ "cacheReadTokens: { $sum: '$cacheReadTokens' }, "
					+ "cacheWriteTokens: { $sum: '$cacheWriteTokens' }, "
					+ "costUsd: { $sum: '$costUsd' }, "
					+ "thinkingTokens: { $sum: '$thinkingTokens' }, "
					+ "unpricedModelCalls: { $sum: { $cond: [ { $and: [ { $eq: [ '$kind', 'API' ] }, "
					+ "{ $eq: [ { $ifNull: [ '$costUsd', null ] }, null ] } ] }, 1, 0 ] } } } }" })
	SummedFigures sumAll();

	/**
	 * The oldest and newest day held. {@code day} is an ISO date string, so ordering it
	 * lexicographically orders it chronologically.
	 */
	Optional<UsageEventEntity> findFirstByOrderByDayAsc();

	Optional<UsageEventEntity> findFirstByOrderByDayDesc();
}
