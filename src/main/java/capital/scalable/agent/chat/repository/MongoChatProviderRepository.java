package capital.scalable.agent.chat.repository;

import java.util.Optional;

import capital.scalable.agent.chat.entity.ChatProviderEntity;

import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;

/**
 * The chat's provider choice, in MongoDB.
 *
 * <p>A document without a name reads as no choice, which is the default provider — the same
 * safe state a fresh install is in.
 */
@Repository
public class MongoChatProviderRepository implements ChatProviderRepository {

	private final ChatProviderDocumentRepository documents;

	public MongoChatProviderRepository(ChatProviderDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<String> read(String chatId) {
		return this.documents.findById(chatId)
				.map(ChatProviderEntity::provider)
				.filter(StringUtils::hasText);
	}

	@Override
	public void write(String chatId, String provider) {
		this.documents.save(ChatProviderEntity.of(chatId, provider));
	}
}
