package capital.scalable.agent.console.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * A settings change waiting for its Telegram code. Keyed by the signed-in address, so a new
 * proposal replaces the old one. Only a salted hash of the code is kept.
 */
@Document(SettingChangeEntity.COLLECTION)
public record SettingChangeEntity(

		@Id String username,

		String key,

		/** In document shape, as it will be written to {@code settings}. */
		Object value,

		String salt,

		String hash,

		/** Mongo removes the document at this instant; the service also refuses it from then on. */
		@Indexed(name = "console_setting_changes_ttl", expireAfter = "0s")
		Instant expiresAt,

		int attempts) {

	public static final String COLLECTION = "console_setting_changes";

	public SettingChangeEntity withAttempt() {
		return new SettingChangeEntity(this.username, this.key, this.value, this.salt, this.hash,
				this.expiresAt, this.attempts + 1);
	}
}
