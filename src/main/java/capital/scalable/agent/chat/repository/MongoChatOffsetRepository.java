package capital.scalable.agent.chat.repository;

import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.chat.entity.ChatOffsetEntity;

/**
 * The Telegram offset, in MongoDB.
 *
 * <p>An adapter: reading and saving are Spring Data's, and the auditing callback stamps
 * {@code savedAt}. What is written here is only the semantics the framework has no opinion about —
 * a missing document is a fresh install, an unreadable offset a lost position, and they differ.
 */
public class MongoChatOffsetRepository implements ChatOffsetRepository {

	private final ChatOffsetDocumentRepository documents;

	public MongoChatOffsetRepository(ChatOffsetDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<Long> read() {
		ChatOffsetEntity stored = this.documents.findById(ChatOffsetEntity.TELEGRAM).orElse(null);
		if (Objects.isNull(stored)) {
			return Optional.of(0L);   // never stored: a fresh install, not a lost position
		}
		if (stored.offset() == null || stored.offset() < 0) {
			return Optional.empty();
		}
		return Optional.of(stored.offset());
	}

	@Override
	public void write(long offset) {
		this.documents.save(ChatOffsetEntity.telegram(offset));
	}
}
