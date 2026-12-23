package capital.scalable.agent.chat.repository;

import java.util.Optional;

import capital.scalable.agent.chat.entity.ChatStateEntity;

import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

/**
 * The chat's provider choice, in MongoDB, on the chat's state document beside its conversation.
 *
 * <p>A document without a name reads as no choice, which is the default provider — the same
 * safe state a fresh install is in.
 */
@Repository
public class MongoChatProviderRepository implements ChatProviderRepository {

	private final ChatStateDocumentRepository documents;

	public MongoChatProviderRepository(ChatStateDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<String> read(String chatId) {
		return this.documents.findById(chatId)
				.map(ChatStateEntity::provider)
				.filter(StringUtils::hasText);
	}

	@Override
	public void write(String chatId, String provider) {
		// The conversation is on the same document, written by the poller as this may be by the console.
		synchronized (this.documents) {
			ChatStateEntity state = this.documents.findById(chatId)
					.orElseGet(() -> ChatStateEntity.empty(chatId));
			this.documents.save(state.withProvider(provider));
		}
	}
}
