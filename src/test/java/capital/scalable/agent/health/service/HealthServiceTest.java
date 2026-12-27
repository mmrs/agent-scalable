package capital.scalable.agent.health.service;

import capital.scalable.agent.config.service.SettingsService;
import capital.scalable.agent.ingest.repository.IngestStateRepository;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessResourceFailureException;
import org.mockito.Mockito;
import java.time.ZoneOffset;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("host memory counts the cache Linux would hand back as available")
class HealthServiceTest {

	@Test
	@DisplayName("MemAvailable is read, not MemFree, and a missing file gives nothing")
	void availableMemory(@TempDir Path dir) throws IOException {
		Path meminfo = dir.resolve("meminfo");
		Files.writeString(meminfo, """
				MemTotal:       16000000 kB
				MemFree:         1000000 kB
				MemAvailable:    9000000 kB
				""");

		assertThat(HealthService.available(meminfo)).contains(9_000_000L * 1024);
		assertThat(HealthService.available(dir.resolve("absent"))).isEmpty();
	}

	@Test
	@DisplayName("a missing or two-day-old database backup is a warning, and a half-written one does not count")
	void backupAge(@TempDir Path dir) throws IOException {
		Instant now = Instant.now();
		assertThat(HealthService.backup(dir.resolve("absent"), now).state()).isEqualTo("warn");
		Files.writeString(dir.resolve(".partial"), "x");
		assertThat(HealthService.backup(dir, now).state()).isEqualTo("warn");

		Files.writeString(dir.resolve("agent-scalable-1.archive.gz"), "x");

		assertThat(HealthService.backup(dir, now).state()).isEqualTo("ok");
		assertThat(HealthService.backup(dir, now.plus(Duration.ofDays(3))).state()).isEqualTo("warn");
	}

	@Test
	@DisplayName("a database that does not answer costs the ingest section, not the page")
	void aDeadDatabaseIsReported() {
		IngestStateRepository states = Mockito.mock(IngestStateRepository.class);
		Mockito.when(states.findById(Mockito.any())).thenThrow(new DataAccessResourceFailureException("down"));

		HealthService.Section section = new HealthService(null, states, Mockito.mock(SettingsService.class), null, null,
				null, Mockito.mock(Environment.class), Clock.systemUTC(), ZoneOffset.UTC).ingest();

		assertThat(section.state()).isEqualTo("error");
		assertThat(section.checks()).singleElement().asString().contains("could not be read");
	}
}
