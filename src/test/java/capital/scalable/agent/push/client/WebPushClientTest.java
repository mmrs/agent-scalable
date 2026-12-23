package capital.scalable.agent.push.client;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebPushClientTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-22T10:00:00Z"), ZoneOffset.UTC);

	private static final KeyPair VAPID = WebPushClient.ephemeral();

	private static WebPushClient client() {
		return new WebPushClient(publicOf(VAPID), privateOf(VAPID), "https://example.ts.net",
				Duration.ofHours(6), Duration.ofSeconds(5), CLOCK);
	}

	@Test
	@DisplayName("the browser holding the subscription's key can open the message, and gets it back exactly")
	void browserCanDecrypt() throws Exception {
		KeyPair browser = WebPushClient.ephemeral();
		byte[] auth = new byte[16];
		Arrays.fill(auth, (byte) 7);
		byte[] payload = "{\"title\":\"💰 SELL · Apple (AAPL)\"}".getBytes(StandardCharsets.UTF_8);

		byte[] body = WebPushClient.encrypt(payload, WebPushClient.point((ECPublicKey) browser.getPublic()),
				auth, WebPushClient.ephemeral(), new byte[16]);

		assertThat(decrypt(body, browser, auth)).isEqualTo(payload);
	}

	@Test
	@DisplayName("another browser's key cannot open it")
	void strangerCannotDecrypt() {
		KeyPair browser = WebPushClient.ephemeral();
		byte[] auth = new byte[16];
		byte[] body = WebPushClient.encrypt("secret".getBytes(StandardCharsets.UTF_8),
				WebPushClient.point((ECPublicKey) browser.getPublic()), auth, WebPushClient.ephemeral(),
				new byte[16]);

		assertThatThrownBy(() -> decrypt(body, WebPushClient.ephemeral(), auth))
				.isInstanceOf(Exception.class);
	}

	@Test
	@DisplayName("the VAPID token is signed by the configured key and names the push service's origin")
	void vapidTokenVerifies() throws Exception {
		String header = client().vapid("https://fcm.googleapis.com/fcm/send/abc:def");

		assertThat(header).startsWith("vapid t=").contains(", k=" + publicOf(VAPID));
		String token = header.substring("vapid t=".length(), header.indexOf(','));
		String[] parts = token.split("\\.");
		Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
		verifier.initVerify(VAPID.getPublic());
		verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
		assertThat(verifier.verify(Base64.getUrlDecoder().decode(parts[2]))).isTrue();

		JsonNode claims = new ObjectMapper().readTree(Base64.getUrlDecoder().decode(parts[1]));
		assertThat(claims.get("aud").asString()).isEqualTo("https://fcm.googleapis.com");
		assertThat(claims.get("sub").asString()).isEqualTo("https://example.ts.net");
		assertThat(claims.get("exp").asLong())
				.isEqualTo(CLOCK.instant().plus(Duration.ofHours(12)).getEpochSecond());
	}

	@Test
	@DisplayName("keys from two different pairs stop the start, naming both settings")
	void mismatchedPairIsRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> new WebPushClient(
				publicOf(WebPushClient.ephemeral()), privateOf(VAPID), "mailto:owner@example.com",
				Duration.ofHours(6), Duration.ofSeconds(5), CLOCK))
				.withMessageContaining("agent.push.public-key");
	}

	@ParameterizedTest
	@ValueSource(strings = { "https://fcm.googleapis.com/fcm/send/x",
			"https://updates.push.services.mozilla.com/wpush/v2/x",
			"https://wns2-par02p.notify.windows.com/w/?token=x", "https://web.push.apple.com/x" })
	@DisplayName("the browsers' own push services are allowed")
	void pushServicesAllowed(String endpoint) {
		assertThat(WebPushClient.isPushService(endpoint)).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "http://fcm.googleapis.com/fcm/send/x", "https://127.0.0.1:8721/mcp",
			"https://storage.googleapis.com/x", "https://fcm.googleapis.com:8443/x",
			"https://evil.example/fcm.googleapis.com", "https://notify.windows.com.evil.example/x",
			"https://user@fcm.googleapis.com/x", "not a url", "" })
	@DisplayName("anything else is refused before a request exists")
	void everythingElseRefused(String endpoint) {
		assertThat(WebPushClient.isPushService(endpoint)).isFalse();
	}

	/** RFC 8291 from the browser's side, written out independently of the sender's code path. */
	private static byte[] decrypt(byte[] body, KeyPair browser, byte[] auth) throws Exception {
		ByteBuffer in = ByteBuffer.wrap(body);
		byte[] salt = new byte[16];
		in.get(salt);
		in.getInt();
		byte[] senderKey = new byte[in.get()];
		in.get(senderKey);
		byte[] sealed = new byte[in.remaining()];
		in.get(sealed);

		KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
		agreement.init(browser.getPrivate());
		agreement.doPhase(WebPushClient.publicKey(senderKey), true);
		byte[] browserKey = WebPushClient.point((ECPublicKey) browser.getPublic());
		byte[] info = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), browserKey, senderKey,
				new byte[] { 1 });
		byte[] ikm = hmac(hmac(auth, agreement.generateSecret()), info);
		byte[] prk = hmac(salt, ikm);
		byte[] key = Arrays.copyOf(hmac(prk, concat("Content-Encoding: aes128gcm\0"
				.getBytes(StandardCharsets.US_ASCII), new byte[] { 1 })), 16);
		byte[] nonce = Arrays.copyOf(hmac(prk, concat("Content-Encoding: nonce\0"
				.getBytes(StandardCharsets.US_ASCII), new byte[] { 1 })), 12);

		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
		byte[] padded = cipher.doFinal(sealed);
		assertThat(padded[padded.length - 1]).as("the last record's delimiter").isEqualTo((byte) 2);
		return Arrays.copyOf(padded, padded.length - 1);
	}

	private static byte[] hmac(byte[] key, byte[] data) throws Exception {
		Mac mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec(key, "HmacSHA256"));
		return mac.doFinal(data);
	}

	private static byte[] concat(byte[]... parts) {
		ByteBuffer out = ByteBuffer.allocate(Arrays.stream(parts).mapToInt(part -> part.length).sum());
		for (byte[] part : parts) {
			out.put(part);
		}
		return out.array();
	}

	private static String publicOf(KeyPair pair) {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(WebPushClient.point((ECPublicKey) pair.getPublic()));
	}

	private static String privateOf(KeyPair pair) {
		byte[] raw = ((ECPrivateKey) pair.getPrivate()).getS().toByteArray();
		byte[] scalar = new byte[32];
		int length = Math.min(raw.length, 32);
		System.arraycopy(raw, raw.length - length, scalar, 32 - length, length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(scalar);
	}

	@Test
	@DisplayName("a message too long to send is a failed message, and only malformed keys end a subscription")
	void longMessageKeepsTheBrowser() {
		String key = Base64.getUrlEncoder().withoutPadding()
				.encodeToString(WebPushClient.point((ECPublicKey) WebPushClient.ephemeral().getPublic()));
		String auth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
		String endpoint = "https://fcm.googleapis.com/fcm/send/abc";

		assertThat(client().send(new WebPushClient.Subscription(endpoint, key, auth), new byte[9000]).join())
				.isEqualTo(WebPushClient.Outcome.FAILED);
		assertThat(client().send(new WebPushClient.Subscription(endpoint, "AAAA", auth), new byte[9]).join())
				.isEqualTo(WebPushClient.Outcome.GONE);
	}
}
