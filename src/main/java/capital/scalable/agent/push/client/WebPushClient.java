package capital.scalable.agent.push.client;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.ObjectMapper;

/**
 * Sends one Web Push message: the payload encrypted to the browser (RFC 8291, aes128gcm) and the
 * request signed for its push service (VAPID, RFC 8292), with the JDK's own crypto.
 *
 * <p>The push service relays ciphertext it cannot read. Only the browsers' own push services are
 * ever dialled: an endpoint elsewhere is refused before a request exists, so a subscription cannot
 * turn the server into a client of some address inside the network.
 */
@Slf4j
public class WebPushClient {

	/** Chrome's, Firefox's, Edge's and Safari's push services; a leading dot matches any subdomain. */
	static final List<String> PUSH_HOSTS = List.of("fcm.googleapis.com",
			"updates.push.services.mozilla.com", ".notify.windows.com", ".push.apple.com");

	/** One record holds the whole message; a notification is far smaller. */
	private static final int RECORD_SIZE = 4096;

	/** A VAPID token's life; the push services accept up to a day. */
	private static final Duration TOKEN_LIFE = Duration.ofHours(12);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private static final SecureRandom RANDOM = new SecureRandom();

	private static final ECParameterSpec P256 = p256();

	/** What became of one message. */
	public enum Outcome {

		/** The push service took it. */
		DELIVERED,

		/** The subscription no longer exists; it should be forgotten. */
		GONE,

		/** Refused or unreachable; the subscription stays. */
		FAILED
	}

	/** Where one browser takes its messages, and the keys they are encrypted to. */
	public record Subscription(String endpoint, String p256dh, String auth) {
	}

	private final HttpClient http;

	private final String publicKey;

	private final PrivateKey privateKey;

	private final String subject;

	private final Duration ttl;

	private final Duration timeout;

	private final Clock clock;

	/**
	 * @throws IllegalArgumentException when the keys are malformed or are not a pair, so a
	 *     mistyped secret stops the start naming it rather than failing every send
	 */
	public WebPushClient(String publicKey, String privateKey, String subject, Duration ttl,
			Duration timeout, Clock clock) {
		this.publicKey = publicKey.strip();
		this.privateKey = privateKey(decode(privateKey.strip()));
		this.subject = subject.strip();
		this.ttl = ttl;
		this.timeout = timeout;
		this.clock = clock;
		this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
		requirePair(publicKey(decode(this.publicKey)), this.privateKey);
		if (!this.subject.startsWith("mailto:") && !this.subject.startsWith("https://")) {
			throw new IllegalArgumentException("agent.push.subject must be a mailto: or https: URL");
		}
	}

	/** Whether an endpoint is one of the browsers' push services, over https on its default port. */
	public static boolean isPushService(String endpoint) {
		try {
			URI uri = URI.create(Objects.toString(endpoint, ""));
			String host = Objects.toString(uri.getHost(), "").toLowerCase(Locale.ROOT);
			return "https".equals(uri.getScheme()) && uri.getPort() == -1
					&& Objects.isNull(uri.getUserInfo())
					&& PUSH_HOSTS.stream().anyMatch(allowed -> allowed.startsWith(".")
							? host.endsWith(allowed) : host.equals(allowed));
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/** Whether a subscription's keys are a P-256 point and a 16-byte secret. */
	public static boolean hasValidKeys(String p256dh, String auth) {
		try {
			publicKey(decode(p256dh));
			return decode(auth).length == 16;
		}
		catch (IllegalArgumentException ex) {
			return false;
		}
	}

	/** Encrypts and sends; never throws, and the future never fails. */
	public CompletableFuture<Outcome> send(Subscription subscription, byte[] payload) {
		HttpRequest request;
		try {
			if (!isPushService(subscription.endpoint())
					|| !hasValidKeys(subscription.p256dh(), subscription.auth())) {
				// Never deliverable, whatever is sent to it.
				log.warn("Push subscription is malformed and is dropped.");
				return CompletableFuture.completedFuture(Outcome.GONE);
			}
			byte[] body = encrypt(payload, decode(subscription.p256dh()), decode(subscription.auth()),
					ephemeral(), salt());
			request = HttpRequest.newBuilder(URI.create(subscription.endpoint()))
					.timeout(this.timeout)
					.header("TTL", Long.toString(this.ttl.toSeconds()))
					.header("Urgency", "high")
					.header("Content-Encoding", "aes128gcm")
					.header("Content-Type", "application/octet-stream")
					.header("Authorization", vapid(subscription.endpoint()))
					.POST(HttpRequest.BodyPublishers.ofByteArray(body))
					.build();
		}
		catch (RuntimeException ex) {
			// This message's failure, not the browser's: the subscription stays.
			log.warn("Push message could not be built: {}", ex.getMessage());
			return CompletableFuture.completedFuture(Outcome.FAILED);
		}
		return this.http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
				.thenApply(WebPushClient::outcome)
				.exceptionally(ex -> {
					log.warn("Push service unreachable: {}", ex.getMessage());
					return Outcome.FAILED;
				});
	}

	private static Outcome outcome(HttpResponse<String> response) {
		int status = response.statusCode();
		if (status >= 200 && status < 300) {
			return Outcome.DELIVERED;
		}
		if (status == 404 || status == 410) {
			return Outcome.GONE;
		}
		String body = Objects.toString(response.body(), "").strip();
		log.warn("Push service refused a message: HTTP {} {}", status,
				body.length() > 200 ? body.substring(0, 200) : body);
		return Outcome.FAILED;
	}

	/** The {@code Authorization} header: a signed token naming the push service's origin. */
	String vapid(String endpoint) {
		URI uri = URI.create(endpoint);
		Map<String, Object> claims = new LinkedHashMap<>();
		claims.put("aud", uri.getScheme() + "://" + uri.getHost());
		claims.put("exp", this.clock.instant().plus(TOKEN_LIFE).getEpochSecond());
		claims.put("sub", this.subject);
		String signed = encode(MAPPER.writeValueAsBytes(Map.of("typ", "JWT", "alg", "ES256"))) + "."
				+ encode(MAPPER.writeValueAsBytes(claims));
		try {
			Signature signature = Signature.getInstance("SHA256withECDSAinP1363Format");
			signature.initSign(this.privateKey);
			signature.update(signed.getBytes(StandardCharsets.US_ASCII));
			return "vapid t=" + signed + "." + encode(signature.sign()) + ", k=" + this.publicKey;
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("could not sign the VAPID token", ex);
		}
	}

	/**
	 * The message body for one browser: {@code salt | record size | key length | sender key},
	 * then the payload sealed with a key only that browser can derive.
	 */
	static byte[] encrypt(byte[] payload, byte[] browserKey, byte[] authSecret, KeyPair sender,
			byte[] salt) {
		if (browserKey.length != 65 || authSecret.length != 16 || salt.length != 16) {
			throw new IllegalArgumentException("a subscription needs a 65-byte key and a 16-byte secret");
		}
		if (payload.length > RECORD_SIZE - 17) {
			throw new IllegalArgumentException("the payload does not fit one record");
		}
		try {
			byte[] senderKey = point((ECPublicKey) sender.getPublic());
			KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
			agreement.init(sender.getPrivate());
			agreement.doPhase(publicKey(browserKey), true);
			byte[] shared = agreement.generateSecret();

			byte[] ikm = hmac(hmac(authSecret, shared),
					bytes("WebPush: info\0"), browserKey, senderKey, new byte[] { 1 });
			byte[] prk = hmac(salt, ikm);
			byte[] key = Arrays.copyOf(hmac(prk, bytes("Content-Encoding: aes128gcm\0"),
					new byte[] { 1 }), 16);
			byte[] nonce = Arrays.copyOf(hmac(prk, bytes("Content-Encoding: nonce\0"),
					new byte[] { 1 }), 12);

			Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
			cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
					new GCMParameterSpec(128, nonce));
			byte[] padded = Arrays.copyOf(payload, payload.length + 1);
			padded[payload.length] = 2;   // the delimiter of the last, and only, record
			byte[] sealed = cipher.doFinal(padded);

			return ByteBuffer.allocate(16 + 4 + 1 + senderKey.length + sealed.length)
					.put(salt).putInt(RECORD_SIZE).put((byte) senderKey.length).put(senderKey)
					.put(sealed).array();
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalArgumentException("the subscription's key is not a P-256 point", ex);
		}
	}

	/** A fresh P-256 pair for one message, as RFC 8291 requires. */
	static KeyPair ephemeral() {
		try {
			KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
			generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
			return generator.generateKeyPair();
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("P-256 is unavailable", ex);
		}
	}

	private static byte[] salt() {
		byte[] salt = new byte[16];
		RANDOM.nextBytes(salt);
		return salt;
	}

	/** The uncompressed point: {@code 0x04 | x | y}, each coordinate 32 bytes. */
	static byte[] point(ECPublicKey key) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(65);
		out.write(4);
		out.writeBytes(fixed32(key.getW().getAffineX()));
		out.writeBytes(fixed32(key.getW().getAffineY()));
		return out.toByteArray();
	}

	static ECPublicKey publicKey(byte[] point) {
		if (point.length != 65 || point[0] != 4) {
			throw new IllegalArgumentException("not an uncompressed P-256 point");
		}
		try {
			ECPoint w = new ECPoint(new BigInteger(1, Arrays.copyOfRange(point, 1, 33)),
					new BigInteger(1, Arrays.copyOfRange(point, 33, 65)));
			return (ECPublicKey) KeyFactory.getInstance("EC")
					.generatePublic(new ECPublicKeySpec(w, P256));
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalArgumentException("not a point on P-256", ex);
		}
	}

	static PrivateKey privateKey(byte[] scalar) {
		if (scalar.length != 32) {
			throw new IllegalArgumentException("agent.push.private-key must be 32 bytes, base64url");
		}
		try {
			return KeyFactory.getInstance("EC")
					.generatePrivate(new ECPrivateKeySpec(new BigInteger(1, scalar), P256));
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalArgumentException("agent.push.private-key is not a P-256 key", ex);
		}
	}

	/** Signs and verifies one probe, so a public and private key from different pairs stop the start. */
	private static void requirePair(ECPublicKey publicKey, PrivateKey privateKey) {
		try {
			byte[] probe = bytes("vapid pair check");
			Signature signer = Signature.getInstance("SHA256withECDSA");
			signer.initSign(privateKey);
			signer.update(probe);
			byte[] signed = signer.sign();
			Signature verifier = Signature.getInstance("SHA256withECDSA");
			verifier.initVerify(publicKey);
			verifier.update(probe);
			if (!verifier.verify(signed)) {
				throw new IllegalArgumentException(
						"agent.push.public-key and agent.push.private-key are not one pair");
			}
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalArgumentException("the VAPID keys could not be checked", ex);
		}
	}

	private static byte[] fixed32(BigInteger value) {
		byte[] raw = value.toByteArray();
		byte[] out = new byte[32];
		int length = Math.min(raw.length, 32);
		System.arraycopy(raw, raw.length - length, out, 32 - length, length);
		return out;
	}

	private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key, "HmacSHA256"));
		for (byte[] part : parts) {
			mac.update(part);
		}
		return mac.doFinal();
	}

	private static ECParameterSpec p256() {
		try {
			AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
			parameters.init(new ECGenParameterSpec("secp256r1"));
			return parameters.getParameterSpec(ECParameterSpec.class);
		}
		catch (GeneralSecurityException ex) {
			throw new IllegalStateException("P-256 is unavailable", ex);
		}
	}

	private static byte[] bytes(String text) {
		return text.getBytes(StandardCharsets.US_ASCII);
	}

	static byte[] decode(String base64url) {
		return Base64.getUrlDecoder().decode(Objects.toString(base64url, "").strip()
				.replace('+', '-').replace('/', '_').replace("=", ""));
	}

	static String encode(byte[] bytes) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
