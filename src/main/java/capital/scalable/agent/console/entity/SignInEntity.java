package capital.scalable.agent.console.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One remembered sign-in: a device that signed in with a code and stays signed in across deploys.
 *
 * <p>The token is rotated on every use and kept only as a hash. The document leaves at its
 * absolute end, however recently it was used.
 */
@Document(SignInEntity.COLLECTION)
public record SignInEntity(

		@Id String series,

		@Indexed(name = "console_sign_ins_username")
		String username,

		String tokenHash,

		Instant startedAt,

		Instant lastUsedAt,

		@Indexed(name = "console_sign_ins_ttl", expireAfter = "0s")
		Instant expiresAt,

		/** What signed in, as its browser named itself: "iPhone · Safari". Null on older rows. */
		String device,

		/** The hash before the last rotation, honoured for a moment in case a request crossed it. */
		String previousTokenHash) {

	public static final String COLLECTION = "console_sign_ins";

	public SignInEntity named(String device) {
		return new SignInEntity(this.series, this.username, this.tokenHash, this.startedAt,
				this.lastUsedAt, this.expiresAt, device, this.previousTokenHash);
	}

	public SignInEntity used(String newTokenHash, Instant at) {
		return new SignInEntity(this.series, this.username, newTokenHash, this.startedAt, at,
				this.expiresAt, this.device, this.tokenHash);
	}
}
