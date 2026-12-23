package capital.scalable.agent.chat.repository;

import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.chat.entity.ChatStateEntity;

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

	private final ChatStateDocumentRepository documentRepository;

	public MongoChatConversationRepository(ChatStateDocumentRepository documentRepository) {
		this.documentRepository = documentRepository;
	}

	@Override
	public Optional<Conversation> read(String chatId) {
		ChatStateEntity stored = this.documentRepository.findById(chatId).orElse(null);
		if (Objects.isNull(stored) || !StringUtils.hasText(stored.resumeId())
				|| Objects.isNull(stored.completedAt()) || Objects.isNull(stored.redacted())
				|| !StringUtils.hasText(stored.resumeProvider())) {
			return Optional.empty();
		}
		return Optional.of(new Conversation(stored.resumeId(), stored.completedAt(),
				stored.redacted(), stored.resumeProvider()));
	}

	@Override
	public void write(String chatId, Conversation conversation) {
		// The provider choice is on the same document and the console writes it from its own thread.
		synchronized (this.documentRepository) {
			ChatStateEntity state = this.documentRepository.findById(chatId)
					.orElseGet(() -> ChatStateEntity.empty(chatId));
			this.documentRepository.save(state.withConversation(conversation.resumeId(),
					conversation.completedAt(), conversation.redacted(), conversation.provider()));
		}
	}

	/** Clears the conversation's fields only: the chat's provider choice is not the CLI's to refuse. */
	@Override
	public void clear(String chatId) {
		synchronized (this.documentRepository) {
			this.documentRepository.findById(chatId)
					.ifPresent(state -> this.documentRepository.save(state.withoutConversation()));
		}
	}
}
