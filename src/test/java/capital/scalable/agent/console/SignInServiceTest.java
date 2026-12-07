package capital.scalable.agent.console;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.console.entity.SignInEntity;
import capital.scalable.agent.console.repository.SignInRepository;
import capital.scalable.agent.console.service.SignInService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("remembered sign-ins: the rotation grace and the live check")
class SignInServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-21T10:00:00Z");

	private final SignInRepository repository = mock(SignInRepository.class);

	private SignInService at(Instant now) {
		return new SignInService(this.repository, Duration.ofDays(14), Duration.ofMinutes(1),
				Clock.fixed(now, ZoneOffset.UTC));
	}

	private void stored(Instant lastUsed) {
		when(this.repository.findById("s")).thenReturn(Optional.of(new SignInEntity("s", "owner",
				"new-hash", NOW.minus(Duration.ofDays(1)), lastUsed, NOW.plus(Duration.ofDays(13)),
				"iPhone · Safari", "old-hash")));
	}

	@Test
	@DisplayName("the token from just before a rotation counts within the grace, and only then")
	void previousTokenWithinGrace() {
		stored(NOW.minusSeconds(3));

		assertThat(at(NOW).justRotated("s", "old-hash", Duration.ofSeconds(10))).hasValue("owner");
		assertThat(at(NOW).justRotated("s", "other", Duration.ofSeconds(10))).isEmpty();
		assertThat(at(NOW.plusSeconds(20)).justRotated("s", "old-hash", Duration.ofSeconds(10))).isEmpty();
		assertThat(at(NOW).justRotated("s", "old-hash", Duration.ZERO)).isEmpty();
	}

	@Test
	@DisplayName("the live check reads the database once, and ending the sign-in takes effect at once")
	void liveCheckIsCachedAndEndingClearsIt() {
		stored(NOW);
		SignInService service = at(NOW);

		assertThat(service.isLive("s")).isTrue();
		assertThat(service.isLive("s")).isTrue();
		verify(this.repository, times(1)).findById("s");

		service.end("owner", "s");
		when(this.repository.findById("s")).thenReturn(Optional.empty());
		assertThat(service.isLive("s")).isFalse();
	}

	@Test
	@DisplayName("a rotation happens only if the presented token is still the stored one")
	void rotationIsConditional() {
		when(this.repository.rotate(org.mockito.ArgumentMatchers.eq("s"), org.mockito.ArgumentMatchers.eq("old"),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(1L, 0L);
		SignInService service = at(NOW);

		assertThat(service.rotate("s", "old", "next")).isTrue();
		assertThat(service.rotate("s", "old", "other")).as("the second of two racing requests").isFalse();
	}

	@Test
	@DisplayName("a lost renewal is recovered only if the sign-in is still as it was read")
	void recoveryIsConditional() {
		when(this.repository.recover(org.mockito.ArgumentMatchers.eq("s"), org.mockito.ArgumentMatchers.eq("old"),
				org.mockito.ArgumentMatchers.eq("cur"), org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.any())).thenReturn(1L, 0L);
		SignInService service = at(NOW);

		assertThat(service.recover("s", "old", "cur", "next")).isTrue();
		assertThat(service.recover("s", "old", "cur", "other")).as("the second of two racing requests").isFalse();
	}

	@Test
	@DisplayName("signing out everywhere marks each sign-in ended, even one the live check had cached")
	void endAllOverridesTheCache() {
		stored(NOW);
		SignInService service = at(NOW);
		assertThat(service.isLive("s")).isTrue();
		SignInEntity signIn = this.repository.findById("s").orElseThrow();
		when(this.repository.findByUsernameOrderByStartedAtDesc("owner")).thenReturn(List.of(signIn));

		service.endAll("owner");

		assertThat(service.isLive("s")).isFalse();
	}

	@Test
	@DisplayName("a sign-in deleted by hand stops counting once the recheck is due, on the same instance")
	void deletionByHandIsSeenAtTheRecheck() {
		stored(NOW);
		AtomicReference<Instant> now = new AtomicReference<>(NOW);
		Clock moving = new Clock() {
			@Override
			public ZoneId getZone() {
				return ZoneOffset.UTC;
			}

			@Override
			public Clock withZone(ZoneId zone) {
				return this;
			}

			@Override
			public Instant instant() {
				return now.get();
			}
		};
		SignInService service = new SignInService(this.repository, Duration.ofDays(14),
				Duration.ofMinutes(1), moving);
		assertThat(service.isLive("s")).isTrue();

		when(this.repository.findById("s")).thenReturn(Optional.empty());
		now.set(NOW.plusSeconds(30));
		assertThat(service.isLive("s")).as("within the recheck the cache still answers").isTrue();

		now.set(NOW.plusSeconds(61));
		assertThat(service.isLive("s")).as("past the recheck the database is asked again").isFalse();
	}

	@Test
	@DisplayName("with the database out, a sign-in already known keeps its answer")
	void outageKeepsTheLastAnswer() {
		stored(NOW);
		SignInService service = new SignInService(this.repository, Duration.ofDays(14), Duration.ZERO,
				Clock.fixed(NOW, ZoneOffset.UTC));
		assertThat(service.isLive("s")).isTrue();

		when(this.repository.findById("s")).thenThrow(new IllegalStateException("database out"));

		assertThat(service.isLive("s")).isTrue();
	}
}
