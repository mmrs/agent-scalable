package capital.scalable.agent.push.entity;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import capital.scalable.agent.config.AlertKind;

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

		/** What subscribed, as its browser named itself: "Windows · Edge", "iPhone · Safari · app". */
		String device,

		Instant createdAt,

		/** When a message last reached its push service; null until one has. */
		Instant lastDeliveredAt,

		/** The kinds this browser takes, within the global browser kinds; null takes all, empty none. */
		Set<AlertKind> kinds,

		/** Nothing is sent before this; null when not paused. */
		Instant pausedUntil) {

	public static final String COLLECTION = "push_subscriptions";

	/** A browser that takes every kind and is not paused. */
	public PushSubscriptionEntity(String id, String endpoint, String p256dh, String auth, String device,
			Instant createdAt, Instant lastDeliveredAt) {
		this(id, endpoint, p256dh, auth, device, createdAt, lastDeliveredAt, null, null);
	}

	public PushSubscriptionEntity delivered(Instant at) {
		return new PushSubscriptionEntity(this.id, this.endpoint, this.p256dh, this.auth, this.device,
				this.createdAt, at, this.kinds, this.pausedUntil);
	}

	public PushSubscriptionEntity withKinds(Set<AlertKind> taken) {
		return new PushSubscriptionEntity(this.id, this.endpoint, this.p256dh, this.auth, this.device,
				this.createdAt, this.lastDeliveredAt, taken, this.pausedUntil);
	}

	public PushSubscriptionEntity paused(Instant until) {
		return new PushSubscriptionEntity(this.id, this.endpoint, this.p256dh, this.auth, this.device,
				this.createdAt, this.lastDeliveredAt, this.kinds, until);
	}

	/** Whether a notification of this kind goes to this browser now; a null kind is a test or sample. */
	public boolean takes(AlertKind kind, Instant now) {
		boolean paused = Objects.nonNull(this.pausedUntil) && now.isBefore(this.pausedUntil);
		return !paused && (Objects.isNull(kind) || Objects.isNull(this.kinds) || this.kinds.contains(kind));
	}
}
