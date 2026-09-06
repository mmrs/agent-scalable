package capital.scalable.agent.chat.repository;

import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.chat.entity.ChatConversationEntity;

import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

/**
 * The resumable conversation, in MongoDB.
 *
 * <p>A half-written document — an id without a time, or the reverse — reads as no conversation
 * rather than failing every question from then on: absence and reset are the same state, so
 * degrading to it is always safe.
 *
 * <p>One without a provider reads the same way: written before provenance existed, it cannot be
 * shown safe to present to whichever CLI answers now.
 */
@Repository
public class MongoChatConversationRepository implements ChatConversationRepository {

	private final ChatConversationDocumentRepository documentRepository;

	public MongoChatConversationRepository(ChatConversationDocumentRepository documentRepository) {
		this.documentRepository = documentRepository;
	}

	@Override
	public Optional<Conversation> read(String chatId) {
		ChatConversationEntity stored = this.documentRepository.findById(chatId).orElse(null);
		if (Objects.isNull(stored) || !StringUtils.hasText(stored.resumeId())
				|| Objects.isNull(stored.completedAt()) || Objects.isNull(stored.redacted())
				|| !StringUtils.hasText(stored.provider())) {
			return Optional.empty();
		}
		return Optional.of(new Conversation(stored.resumeId(), stored.completedAt(),
				stored.redacted(), stored.provider()));
	}

	@Override
	public void write(String chatId, Conversation conversation) {
		this.documentRepository.save(ChatConversationEntity.of(chatId, conversation.resumeId(),
				conversation.completedAt(), conversation.redacted(), conversation.provider()));
	}

	@Override
	public void clear(String chatId) {
		this.documentRepository.deleteById(chatId);
	}
}
