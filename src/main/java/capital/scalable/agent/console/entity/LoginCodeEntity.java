package capital.scalable.agent.console.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * The one live sign-in code for an address. Keyed by the address, so issuing a new code replaces
 * the old one. Only a salted hash is kept, never the code.
 */
@Document(LoginCodeEntity.COLLECTION)
public record LoginCodeEntity(

		@Id String username,

		String salt,

		String hash,

		/** Mongo removes the document at this instant; the service also refuses it from then on. */
		@Indexed(name = "console_login_codes_ttl", expireAfter = "0s")
		Instant expiresAt,

		int attempts) {

	public static final String COLLECTION = "console_login_codes";

	public LoginCodeEntity withAttempt() {
		return new LoginCodeEntity(this.username, this.salt, this.hash, this.expiresAt,
				this.attempts + 1);
	}
}
