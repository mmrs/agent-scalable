package capital.scalable.agent.chat.repository;

import capital.scalable.agent.chat.entity.ChatAuditEntity;

/**
 * Where the chat transcript is kept.
 *
 * <p>Append-only by design: a record is written once and never revised, because an audit that can
 * be edited is not one.
 */
public interface ChatAuditRepository {

	/**
	 * Stores one exchange.
	 *
	 * <p>Must not throw. Losing a record is bad; losing the user's answer because the record could
	 * not be stored is worse, and the caller has already produced the answer by this point.
	 */
	void append(ChatAuditEntity record);
}
