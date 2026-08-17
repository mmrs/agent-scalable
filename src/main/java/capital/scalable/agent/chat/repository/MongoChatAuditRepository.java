package capital.scalable.agent.chat.repository;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.chat.entity.ChatAuditEntity;

/**
 * The chat transcript, in MongoDB.
 *
 * <p>{@code save} rather than {@code insert}: the id is always null here, so Spring Data generates
 * one and no record can overwrite another.
 */
@RequiredArgsConstructor
public class MongoChatAuditRepository implements ChatAuditRepository {

	private final ChatAuditDocumentRepository documents;

	@Override
	public void append(ChatAuditEntity record) {
		this.documents.save(record);
	}
}
