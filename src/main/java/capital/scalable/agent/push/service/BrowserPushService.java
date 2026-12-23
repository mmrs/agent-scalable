package capital.scalable.agent.push.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

import capital.scalable.agent.config.AlertKind;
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

	/** Characters, each at most four bytes. */
	private static final int MAX_TITLE = 100;

	private static final int MAX_BODY = 800;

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
		Optional<PushSubscriptionEntity> known = this.subscriptions.findById(id);
		return this.subscriptions.save(new PushSubscriptionEntity(id,
				request.endpoint(), request.p256dh().strip(), request.auth().strip(), device,
				known.map(PushSubscriptionEntity::createdAt).orElse(this.clock.instant()),
				known.map(PushSubscriptionEntity::lastDeliveredAt).orElse(null),
				known.map(PushSubscriptionEntity::kinds).orElse(null),
				known.map(PushSubscriptionEntity::pausedUntil).orElse(null)));
	}

	/**
	 * Narrows one browser to these kinds: null or every kind takes them all again, an empty set
	 * takes none. Its device, or null.
	 */
	public String setKinds(String id, Set<AlertKind> kinds) {
		Set<AlertKind> taken = Objects.isNull(kinds) || kinds.containsAll(EnumSet.allOf(AlertKind.class))
				? null : Set.copyOf(kinds);
		return update(id, key -> this.subscriptions.setKinds(key, taken));
	}

	/** Holds one browser's notifications until then; null resumes it. Its device, or null. */
	public String pause(String id, Instant until) {
		return update(id, key -> this.subscriptions.setPausedUntil(key, until));
	}

	/** One field, never the whole row: a save would bring back a browser removed meanwhile. */
	private String update(String id, ToLongFunction<String> change) {
		return this.subscriptions.findById(Objects.toString(id, ""))
				// The count is of rows changed, so a row that already held the value answers 0 too.
				.filter(row -> change.applyAsLong(row.id()) > 0 || this.subscriptions.existsById(row.id()))
				.map(row -> Objects.toString(row.device(), "Unknown device")).orElse(null);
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
	 * One notification to every subscribed browser that takes its kind and is not paused.
	 *
	 * @param kind what it is, for each browser's own kinds; null reaches every browser not paused
	 * @param tag a later notification with the same tag replaces this one on the screen
	 * @return how many push services took it, once all have answered
	 */
	public CompletableFuture<Integer> notify(AlertKind kind, String title, String body, String tag) {
		return notify(kind, title, body, tag, "");
	}

	/** As above; a tap opens that instrument's detail in the console, or the reports without one. */
	public CompletableFuture<Integer> notify(AlertKind kind, String title, String body, String tag,
			String isin) {
		Instant now = this.clock.instant();
		return send(row -> row.takes(kind, now), title, body, tag, isin);
	}

	/** A test to one browser, paused or not; to every browser when the id is blank. */
	public CompletableFuture<Integer> test(String id, String title, String body) {
		return send(row -> isBlank(id) || row.id().equals(id), title, body, "test", "");
	}

	/** Whether any browser would show this kind now. */
	public boolean isTaken(AlertKind kind) {
		Instant now = this.clock.instant();
		return isConfigured() && list().stream().anyMatch(row -> row.takes(kind, now));
	}

	/** A push message is one record of 4 KB; a long note is cut rather than lost whole. */
	private static String shortened(String text, int most) {
		String whole = Objects.toString(text, "");
		return whole.codePointCount(0, whole.length()) <= most ? whole
				: whole.substring(0, whole.offsetByCodePoints(0, most - 1)) + "…";
	}

	private CompletableFuture<Integer> send(Predicate<PushSubscriptionEntity> to, String title,
			String body, String tag, String isin) {
		if (!isConfigured()) {
			return CompletableFuture.completedFuture(0);
		}
		List<PushSubscriptionEntity> all;
		byte[] payload;
		try {
			all = list().stream().filter(to).toList();
			Map<String, String> message = new LinkedHashMap<>();
			message.put("title", shortened(title, MAX_TITLE));
			message.put("body", shortened(body, MAX_BODY));
			message.put("tag", Objects.toString(tag, ""));
			message.put("isin", Objects.toString(isin, ""));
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
					this.subscriptions.markDelivered(subscription.id(), this.clock.instant());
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
