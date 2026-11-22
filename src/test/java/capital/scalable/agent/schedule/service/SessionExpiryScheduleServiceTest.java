package capital.scalable.agent.schedule.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import capital.scalable.agent.broker.entity.SessionSightingEntity;
import capital.scalable.agent.broker.repository.SessionSightingRepository;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.chat.service.AlertDeliveryService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionExpiryScheduleServiceTest {

	private static final Instant NOW = Instant.parse("2026-11-22T10:00:00Z");

	@TempDir
	Path dir;

	private Path file;

	private SessionSightingRepository sightings;

	private SessionExpiryScheduleService service;

	private AlertDeliveryService delivery;

	@BeforeEach
	void setUp() {
		this.file = this.dir.resolve("session.json");
		this.sightings = mock(SessionSightingRepository.class);
		this.delivery = mock(AlertDeliveryService.class);
		when(this.delivery.notifyOperationalHtml(any())).thenReturn(new AlertDeliveryService.Result(1, 0));
		this.service = new SessionExpiryScheduleService(new SessionFileModeService(this.file), this.sightings,
				new SessionExpiryService(Duration.ofDays(7), Duration.ofHours(24), ZoneId.of("Europe/Berlin")),
				this.delivery, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private void signedIn(String mode) throws Exception {
		String claims = Base64.getUrlEncoder().withoutPadding().encodeToString(
				"{\"https://de.scalable.capital/session_id\":\"s-1\"}".getBytes(StandardCharsets.UTF_8));
		Files.writeString(this.file, "{" + (mode == null ? "" : "\"mode\":\"" + mode + "\",")
				+ "\"session\":{\"access_token\":\"h." + claims + ".sig\"}}");
	}

	private SessionSightingEntity saved() {
		ArgumentCaptor<SessionSightingEntity> captor = ArgumentCaptor.forClass(SessionSightingEntity.class);
		verify(this.sightings).save(captor.capture());
		return captor.getValue();
	}

	@Test
	@DisplayName("a new read-only sign-in is recorded as read-only")
	void readOnly() throws Exception {
		signedIn("local_read_only");
		when(this.sightings.find(any())).thenReturn(Optional.empty());

		assertThat(this.service.observe()).isEmpty();

		assertThat(saved()).extracting(SessionSightingEntity::mode, SessionSightingEntity::readOnly,
				SessionSightingEntity::firstSeenAt).containsExactly("local_read_only", true, NOW);
	}

	@Test
	@DisplayName("a sign-in that declares no mode, as a terminal one without the flag, is recorded as not read-only")
	void notReadOnly() throws Exception {
		signedIn(null);
		when(this.sightings.find(any())).thenReturn(Optional.empty());

		assertThat(this.service.observe()).hasValueSatisfying(text -> assertThat(text).contains("not read-only", "/login"));
		verify(this.delivery).notifyOperationalHtml(SessionExpiryService.notReadOnlyMessage());

		assertThat(saved()).extracting(SessionSightingEntity::mode, SessionSightingEntity::readOnly)
				.containsExactly("", false);
	}

	@Test
	@DisplayName("a sign-in already known not to be read-only is not warned about again")
	void warnsOnce() throws Exception {
		signedIn(null);
		when(this.sightings.find(any())).thenReturn(Optional.of(
				new SessionSightingEntity("x", NOW.minusSeconds(3600), null, "", false, null)));

		assertThat(this.service.observe()).isEmpty();
		verify(this.delivery, never()).notifyOperationalHtml(any());
	}

	@Test
	@DisplayName("a sign-in seen before the mode was kept gains it once, and is not rewritten after")
	void backfillsOnce() throws Exception {
		signedIn("local_read_only");
		SessionSightingEntity old = new SessionSightingEntity("x", NOW.minusSeconds(3600), null);
		when(this.sightings.find(any())).thenReturn(Optional.of(old));

		this.service.observe();
		SessionSightingEntity now = saved();
		assertThat(now.readOnly()).isTrue();
		assertThat(now.firstSeenAt()).isEqualTo(old.firstSeenAt());

		SessionSightingRepository again = mock(SessionSightingRepository.class);
		when(again.find(any())).thenReturn(Optional.of(now));
		new SessionExpiryScheduleService(new SessionFileModeService(this.file), again,
				new SessionExpiryService(Duration.ofDays(7), Duration.ofHours(24), ZoneId.of("Europe/Berlin")),
				this.delivery, Clock.fixed(NOW, ZoneOffset.UTC)).observe();
		verify(again, never()).save(any());
	}

	@Test
	@DisplayName("a session file without the sign-in marks the newest one ended, once")
	void endsOnce() {
		SessionSightingEntity newest = new SessionSightingEntity("x", NOW.minusSeconds(3600), null, "", false, null);
		when(this.sightings.newest()).thenReturn(Optional.of(newest));

		this.service.observe();
		assertThat(saved().endedAt()).isEqualTo(NOW);

		SessionSightingRepository again = mock(SessionSightingRepository.class);
		when(again.newest()).thenReturn(Optional.of(newest.ended(NOW)));
		new SessionExpiryScheduleService(new SessionFileModeService(this.file), again,
				new SessionExpiryService(Duration.ofDays(7), Duration.ofHours(24), ZoneId.of("Europe/Berlin")),
				this.delivery, Clock.fixed(NOW, ZoneOffset.UTC)).observe();
		verify(again, never()).save(any());
	}
}
