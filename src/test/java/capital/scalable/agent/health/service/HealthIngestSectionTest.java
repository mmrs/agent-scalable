package capital.scalable.agent.health.service;

import java.time.Duration;
import java.time.Instant;

import capital.scalable.agent.ingest.model.IngestDataset;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the health page says how fresh each stored dataset is, from the store alone")
class HealthIngestSectionTest extends BaseIT {

	@Autowired
	private HealthService health;

	private HealthService.Section section() {
		return this.health.sections().stream().filter(s -> s.title().equals("Data from the broker"))
				.findFirst().orElseThrow();
	}

	@Test
	@DisplayName("before any read the snapshot is 'not read yet', with its cadence")
	void beforeAnyRead() {
		HealthService.Check snapshot = section().checks().stream()
				.filter(check -> check.label().equals("Portfolio snapshot")).findFirst().orElseThrow();

		assertThat(section().checks()).hasSize(3);
		assertThat(snapshot.value()).contains("not read yet").contains("0 * * * * *");
		assertThat(snapshot.state()).isEqualTo("info");
	}

	@Test
	@DisplayName("after a read it shows when it was read, and is ok")
	void afterARead() {
		ingestFixtures();

		HealthService.Check snapshot = section().checks().stream()
				.filter(check -> check.label().equals("Portfolio snapshot")).findFirst().orElseThrow();

		assertThat(snapshot.value()).contains("read ").contains("ago");
		assertThat(snapshot.state()).isEqualTo("ok");
	}

	@Test
	@DisplayName("an old snapshot counts as late only while the market has been open; the others always do")
	void snapshotIsNotDueOutsideHours() {
		Duration span = Duration.ofMinutes(3);
		Instant tuesdayNoon = Instant.parse("2026-12-22T11:00:00Z");
		Instant sundayNoon = Instant.parse("2026-12-20T11:00:00Z");
		Instant tuesdayNight = Instant.parse("2026-12-22T22:30:00Z");

		assertThat(this.health.expected(IngestDataset.SNAPSHOT, tuesdayNoon, span)).isTrue();
		assertThat(this.health.expected(IngestDataset.SNAPSHOT, sundayNoon, span)).isFalse();
		assertThat(this.health.expected(IngestDataset.SNAPSHOT, tuesdayNight, span)).isFalse();
		assertThat(this.health.expected(IngestDataset.SNAPSHOT, Instant.parse("2026-12-22T05:01:00Z"), span))
				.as("just opened: nothing was due yet").isFalse();
		assertThat(this.health.expected(IngestDataset.TRANSACTIONS, sundayNoon, span)).isTrue();
	}
}
