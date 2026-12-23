package capital.scalable.agent.push.service;

import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.config.AlertKind;

import capital.scalable.agent.push.client.WebPushClient;
import capital.scalable.agent.push.client.WebPushClient.Outcome;
import capital.scalable.agent.push.entity.PushSubscriptionEntity;
import capital.scalable.agent.push.repository.PushSubscriptionRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BrowserPushServiceTest {

	private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-22T10:00:00Z"), ZoneOffset.UTC);

	private static final String ENDPOINT = "https://fcm.googleapis.com/fcm/send/abc";

	private final PushSubscriptionRepository repository = mock(PushSubscriptionRepository.class);

	private final WebPushClient client = mock(WebPushClient.class);

	private final BrowserPushService push = new BrowserPushService(this.repository, this.client, "KEY", CLOCK);

	private static String browserKey() {
		KeyPair pair = WebPushClientKeys.pair();
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString(WebPushClientKeys.point((ECPublicKey) pair.getPublic()));
	}

	private static final String AUTH = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);

	private PushSubscriptionEntity stored() {
		return new PushSubscriptionEntity(BrowserPushService.idOf(ENDPOINT), ENDPOINT, browserKey(), AUTH,
				"Windows · Edge", CLOCK.instant(), null);
	}

	@Test
	@DisplayName("an endpoint that is not a browser push service is refused and nothing is saved")
	void foreignEndpointRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> this.push.subscribe(
				new BrowserPushService.Request("https://127.0.0.1:8721/mcp", browserKey(), AUTH), "x"));
		verifyNoInteractions(this.repository);
	}

	@Test
	@DisplayName("keys that are not a P-256 point and a 16-byte secret are refused")
	void malformedKeysRefused() {
		assertThatIllegalArgumentException().isThrownBy(() -> this.push.subscribe(
				new BrowserPushService.Request(ENDPOINT, "AAAA", AUTH), "x"));
		verify(this.repository, never()).save(any());
	}

	@Test
	@DisplayName("subscribing the same browser again keeps one row and its first date")
	void resubscribeKeepsOneRow() {
		PushSubscriptionEntity first = new PushSubscriptionEntity(BrowserPushService.idOf(ENDPOINT), ENDPOINT,
				browserKey(), AUTH, "Windows · Edge", Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-11-02T00:00:00Z"));
		when(this.repository.findById(first.id())).thenReturn(Optional.of(first));
		when(this.repository.save(any())).thenAnswer(call -> call.getArgument(0));

		PushSubscriptionEntity saved = this.push.subscribe(
				new BrowserPushService.Request(ENDPOINT, browserKey(), AUTH), "Windows · Edge");

		assertThat(saved.id()).isEqualTo(first.id());
		assertThat(saved.createdAt()).isEqualTo(first.createdAt());
		assertThat(saved.lastDeliveredAt()).isEqualTo(first.lastDeliveredAt());
	}

	@Test
	@DisplayName("a browser its push service no longer knows is forgotten; a delivered one is stamped")
	void outcomesAreSettled() {
		PushSubscriptionEntity gone = stored();
		PushSubscriptionEntity live = new PushSubscriptionEntity("live", ENDPOINT + "2", browserKey(), AUTH,
				"Linux · Chrome", CLOCK.instant(), null);
		when(this.repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(gone, live));
		when(this.client.send(any(), any())).thenAnswer(call -> CompletableFuture.completedFuture(
				((WebPushClient.Subscription) call.getArgument(0)).endpoint().equals(ENDPOINT)
						? Outcome.GONE : Outcome.DELIVERED));

		int delivered = this.push.notify(AlertKind.SELL, "💰 SELL · Apple (AAPL)", "", "sell.AAPL").join();

		assertThat(delivered).isEqualTo(1);
		verify(this.repository).deleteById(gone.id());
		verify(this.repository).markDelivered(live.id(), CLOCK.instant());
		verify(this.repository, never()).save(any());
	}

	@Test
	@DisplayName("the payload carries the instrument's ISIN so a tap can open its detail")
	void payloadCarriesTheIsin() {
		when(this.repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(stored()));
		org.mockito.ArgumentCaptor<byte[]> sent = org.mockito.ArgumentCaptor.forClass(byte[].class);
		when(this.client.send(any(), sent.capture())).thenReturn(CompletableFuture.completedFuture(Outcome.DELIVERED));

		this.push.notify(AlertKind.SELL, "sell", "", "sell.AAPL", "US0378331005").join();

		assertThat(new String(sent.getValue(), java.nio.charset.StandardCharsets.UTF_8))
				.contains("\"isin\":\"US0378331005\"");
	}

	@Test
	@DisplayName("a browser narrowed to some kinds, or paused, is skipped; the rest still get the alert")
	void kindsAndPauseNarrow() {
		PushSubscriptionEntity all = new PushSubscriptionEntity("all", ENDPOINT + "a", browserKey(), AUTH,
				"Linux · Chrome", CLOCK.instant(), null);
		PushSubscriptionEntity watchOnly = all.withKinds(Set.of(AlertKind.WATCH));
		PushSubscriptionEntity paused = new PushSubscriptionEntity("paused", ENDPOINT + "p", browserKey(), AUTH,
				"iPhone · Safari", CLOCK.instant(), null).paused(CLOCK.instant().plusSeconds(3600));
		PushSubscriptionEntity watcher = new PushSubscriptionEntity("watch", ENDPOINT + "w", browserKey(), AUTH,
				"iPhone · Safari · app", CLOCK.instant(), null, Set.of(AlertKind.WATCH), null);
		when(this.repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(all, paused, watcher));
		when(this.client.send(any(), any())).thenReturn(CompletableFuture.completedFuture(Outcome.DELIVERED));

		assertThat(this.push.notify(AlertKind.SELL, "sell", "", "sell.X").join()).isEqualTo(1);
		assertThat(this.push.notify(AlertKind.WATCH, "watch", "", "watch.X").join()).isEqualTo(2);
		assertThat(watchOnly.takes(AlertKind.SELL, CLOCK.instant())).isFalse();
		assertThat(paused.takes(null, CLOCK.instant().plusSeconds(3601))).isTrue();
	}

	@Test
	@DisplayName("a test goes to the one browser asked for, paused or not")
	void testOne() {
		PushSubscriptionEntity paused = stored().paused(CLOCK.instant().plusSeconds(3600));
		PushSubscriptionEntity other = new PushSubscriptionEntity("other", ENDPOINT + "o", browserKey(), AUTH,
				"Linux · Chrome", CLOCK.instant(), null);
		when(this.repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(paused, other));
		when(this.client.send(any(), any())).thenReturn(CompletableFuture.completedFuture(Outcome.DELIVERED));

		assertThat(this.push.test(paused.id(), "t", "b").join()).isEqualTo(1);
		assertThat(this.push.test(null, "t", "b").join()).isEqualTo(2);
	}

	@Test
	@DisplayName("subscribing again keeps the browser's kinds and pause; ticking every kind clears them")
	void resubscribeKeepsOptions() {
		PushSubscriptionEntity first = stored().withKinds(Set.of(AlertKind.BUY)).paused(CLOCK.instant().plusSeconds(60));
		when(this.repository.findById(first.id())).thenReturn(Optional.of(first));
		when(this.repository.save(any())).thenAnswer(call -> call.getArgument(0));

		PushSubscriptionEntity saved = this.push.subscribe(
				new BrowserPushService.Request(ENDPOINT, browserKey(), AUTH), "Windows · Edge");
		assertThat(saved.kinds()).containsExactly(AlertKind.BUY);
		assertThat(saved.pausedUntil()).isEqualTo(first.pausedUntil());

		when(this.repository.setKinds(first.id(), null)).thenReturn(1L, 0L);
		assertThat(this.push.setKinds(first.id(), EnumSet.allOf(AlertKind.class))).isEqualTo("Windows · Edge");
		when(this.repository.existsById(first.id())).thenReturn(true, false);
		assertThat(this.push.setKinds(first.id(), null)).as("saved unchanged").isEqualTo("Windows · Edge");
		assertThat(this.push.setKinds(first.id(), null)).as("removed between the read and the write").isNull();
	}

	@Test
	@DisplayName("an empty choice takes no kind, unlike null, which takes them all")
	void emptyTakesNone() {
		PushSubscriptionEntity first = stored();
		when(this.repository.findById(first.id())).thenReturn(Optional.of(first));

		this.push.setKinds(first.id(), EnumSet.noneOf(AlertKind.class));

		verify(this.repository).setKinds(first.id(), Set.of());
		PushSubscriptionEntity none = first.withKinds(Set.of());
		for (AlertKind kind : AlertKind.values()) {
			assertThat(none.takes(kind, CLOCK.instant())).as(kind.name()).isFalse();
			assertThat(first.takes(kind, CLOCK.instant())).as(kind.name()).isTrue();
		}
	}

	@Test
	@DisplayName("with no key pair the channel is off: nothing is read and nothing is sent")
	void offWithoutKeys() {
		BrowserPushService off = new BrowserPushService(this.repository, null, "KEY", CLOCK);

		assertThat(off.notify(AlertKind.SELL, "t", "b", "g").join()).isZero();
		assertThat(off.publicKey()).isEmpty();
		verifyNoInteractions(this.repository);
	}

	/** Test access to the client's package-private key helpers. */
	private static final class WebPushClientKeys {

		static KeyPair pair() {
			try {
				java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("EC");
				generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
				return generator.generateKeyPair();
			}
			catch (java.security.GeneralSecurityException ex) {
				throw new IllegalStateException(ex);
			}
		}

		static byte[] point(ECPublicKey key) {
			byte[] out = new byte[65];
			out[0] = 4;
			copy(key.getW().getAffineX().toByteArray(), out, 1);
			copy(key.getW().getAffineY().toByteArray(), out, 33);
			return out;
		}

		private static void copy(byte[] raw, byte[] out, int at) {
			int length = Math.min(raw.length, 32);
			System.arraycopy(raw, raw.length - length, out, at + 32 - length, length);
		}
	}

	@Test
	@DisplayName("a long note is cut to fit one push message rather than lost")
	void longBodyIsCut() {
		when(this.repository.findAllByOrderByCreatedAtDesc()).thenReturn(List.of(stored()));
		org.mockito.ArgumentCaptor<byte[]> sent = org.mockito.ArgumentCaptor.forClass(byte[].class);
		when(this.client.send(any(), sent.capture())).thenReturn(CompletableFuture.completedFuture(Outcome.DELIVERED));

		this.push.notify(AlertKind.REMINDER, "note", "😀".repeat(5000), "r").join();

		assertThat(sent.getValue().length).isLessThan(4000);
	}
}
