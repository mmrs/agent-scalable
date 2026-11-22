package capital.scalable.agent.push.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.push.client.WebPushClient;
import capital.scalable.agent.push.client.WebPushClient.Outcome;
import capital.scalable.agent.push.entity.PushSubscriptionEntity;
import capital.scalable.agent.push.repository.PushSubscriptionRepository;

/**
 * The browsers that asked for notifications, and sending one to each of them.
 *
 * <p>Sends never block the caller and never throw: a monitor cycle hands over a notification and
 * moves on. A browser its push service reports gone is forgotten on the spot.
 */
@Slf4j
public class BrowserPushService {

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** Endpoint and keys, as a browser's {@code PushSubscription.toJSON()} gives them. */
	public record Request(String endpoint, String p256dh, String auth) {
	}

	private final PushSubscriptionRepository subscriptions;

	/** Null when no key pair is configured: the channel is off. */
	private final WebPushClient client;

	private final String publicKey;

	private final Clock clock;

	public BrowserPushService(PushSubscriptionRepository subscriptions, WebPushClient client,
			String publicKey, Clock clock) {
		this.subscriptions = subscriptions;
		this.client = client;
		this.publicKey = Objects.toString(publicKey, "").strip();
		this.clock = clock;
	}

	public boolean isConfigured() {
		return Objects.nonNull(this.client);
	}

	/** The key a browser subscribes against; empty when the channel is off. */
	public String publicKey() {
		return isConfigured() ? this.publicKey : "";
	}

	public List<PushSubscriptionEntity> list() {
		return this.subscriptions.findAllByOrderByCreatedAtDesc();
	}

	/**
	 * Saves a browser's subscription, or refreshes the one it already had.
	 *
	 * @throws IllegalArgumentException when the endpoint is not a browser push service or the keys
	 *     are missing
	 */
	public PushSubscriptionEntity subscribe(Request request, String device) {
		if (!WebPushClient.isPushService(request.endpoint())) {
			throw new IllegalArgumentException("not a browser push service");
		}
		if (!WebPushClient.hasValidKeys(request.p256dh(), request.auth())) {
			throw new IllegalArgumentException("the subscription's keys are malformed");
		}
		String id = idOf(request.endpoint());
		return this.subscriptions.save(new PushSubscriptionEntity(id,
				request.endpoint(), request.p256dh().strip(), request.auth().strip(), device,
				this.subscriptions.findById(id).map(PushSubscriptionEntity::createdAt)
						.orElse(this.clock.instant()),
				null));
	}

	/** Forgets a browser, by its row or by the endpoint it unsubscribed from; returns its device. */
	public String remove(String id, String endpoint) {
		String key = isBlank(id) ? idOf(Objects.toString(endpoint, "")) : id;
		return this.subscriptions.findById(key).map(found -> {
			this.subscriptions.deleteById(key);
			return Objects.toString(found.device(), "Unknown device");
		}).orElse(null);
	}

	/**
	 * One notification to every subscribed browser.
	 *
	 * @param tag a later notification with the same tag replaces this one on the screen
	 * @return how many push services took it, once all have answered
	 */
	public CompletableFuture<Integer> notify(String title, String body, String tag) {
		if (!isConfigured()) {
			return CompletableFuture.completedFuture(0);
		}
		List<PushSubscriptionEntity> all;
		byte[] payload;
		try {
			all = list();
			Map<String, String> message = new LinkedHashMap<>();
			message.put("title", Objects.toString(title, ""));
			message.put("body", Objects.toString(body, ""));
			message.put("tag", Objects.toString(tag, ""));
			payload = MAPPER.writeValueAsBytes(message);
		}
		catch (RuntimeException ex) {
			log.warn("Browser notification not sent: {}", ex.getMessage());
			return CompletableFuture.completedFuture(0);
		}
		AtomicInteger delivered = new AtomicInteger();
		CompletableFuture<?>[] sends = all.stream()
				.map(subscription -> this.client.send(new WebPushClient.Subscription(
						subscription.endpoint(), subscription.p256dh(), subscription.auth()), payload)
						.thenAccept(outcome -> settle(subscription, outcome, delivered)))
				.toArray(CompletableFuture[]::new);
		return CompletableFuture.allOf(sends).handle((done, failure) -> delivered.get());
	}

	private void settle(PushSubscriptionEntity subscription, Outcome outcome, AtomicInteger delivered) {
		try {
			switch (outcome) {
				case DELIVERED -> {
					delivered.incrementAndGet();
					this.subscriptions.save(subscription.delivered(this.clock.instant()));
				}
				case GONE -> {
					log.info("Browser notifications ended for {}: its push service no longer knows it.",
							subscription.device());
					this.subscriptions.deleteById(subscription.id());
				}
				case FAILED -> {
					// Logged by the client with the push service's reason; the browser stays.
				}
			}
		}
		catch (RuntimeException ex) {
			log.warn("Could not record a browser notification's outcome: {}", ex.getMessage());
		}
	}

	/** The row's id: a hash, so the endpoint, a capability, never appears in a page or a form. */
	static String idOf(String endpoint) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(endpoint.getBytes(StandardCharsets.UTF_8)), 0, 16);
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 is unavailable", ex);
		}
	}

	private static boolean isBlank(String text) {
		return Objects.isNull(text) || text.isBlank();
	}
}
