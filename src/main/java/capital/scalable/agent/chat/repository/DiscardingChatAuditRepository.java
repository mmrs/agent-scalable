package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatAuditEntity;

/**
 * Records nothing, for fixture runs.
 *
 * <p>A fixture run answers invented questions about invented holdings, and the record of a real
 * account must not carry them — the collection is shared, so a fixture line written there is worse
 * than one in a local file and harder to take back.
 *
 * <p>Discarding rather than collecting: nothing in the agent reads an audit back, so keeping the
 * records would be storage no caller has a use for.
 */
public class DiscardingChatAuditRepository implements ChatAuditRepository {

	@Override
	public void append(ChatAuditEntity record) {
		// Deliberately nothing.
	}
}
