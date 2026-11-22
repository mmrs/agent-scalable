package capital.scalable.agent.push.entity;

import java.time.Instant;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * One browser that asked for notifications: where its push service takes messages for it, and the
 * keys a message is encrypted to so that only that browser can read it.
 *
 * <p>Keyed by a hash of the endpoint, so subscribing the same browser twice keeps one row.
 */
@Document(PushSubscriptionEntity.COLLECTION)
public record PushSubscriptionEntity(

		@Id String id,

		/** The push service's URL for this browser; the service is on the allow-list. */
		String endpoint,

		/** The browser's public key, uncompressed P-256, base64url. */
		String p256dh,

		/** The browser's 16-byte auth secret, base64url. */
		String auth,

		/** What subscribed, as its browser named itself: "Windows · Edge". */
		String device,

		Instant createdAt,

		/** When a message last reached its push service; null until one has. */
		Instant lastDeliveredAt) {

	public static final String COLLECTION = "push_subscriptions";

	public PushSubscriptionEntity delivered(Instant at) {
		return new PushSubscriptionEntity(this.id, this.endpoint, this.p256dh, this.auth, this.device,
				this.createdAt, at);
	}
}
