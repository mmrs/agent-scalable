package capital.scalable.agent.reports.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.reports.entity.AlertJournalEntity;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The journal's read path, against a real database.
 *
 * <p>{@code recent} is a derived query — the order and the limit are the database's, not the
 * adapter's.
 *
 * <p>Exercised here and nowhere else: the index page's own test uses a recording fake, so a sort
 * that silently ran the wrong way would render the oldest cycles as the newest with every other
 * test still green.
 */
@DisplayName("the alert journal in MongoDB")
class MongoAlertJournalRepositoryTest {

	private static final String DATABASE = "agent_alert_journal_test";

	private static MongoTestSupport.Handle mongo;

	private static AlertJournalRepository journal;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		journal = new MongoAlertJournalRepository(
				mongo.repository(AlertJournalDocumentRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void startClean() {
		mongo.emptyDatabase();
	}

	private static AlertJournalEntity sectionAt(String at, String name) {
		return new AlertJournalEntity(null, at.substring(0, 10), LocalDateTime.parse(at),
				"READ-ONLY", "EUR", null,
				List.of(new AlertJournalEntity.Entry("SELL", name, "up 13.77%")));
	}

	@Test
	@DisplayName("recent returns the newest cycles first, whatever order they were written in")
	void recentIsNewestFirst() {
		// Appended oldest-last on purpose: insertion order must not be what answers the query.
		journal.append(sectionAt("2026-08-09T09:57:00", "middle"));
		journal.append(sectionAt("2026-08-11T09:57:00", "newest"));
		journal.append(sectionAt("2026-08-07T09:57:00", "oldest"));

		assertThat(journal.recent(10))
				.extracting(section -> section.entries().getFirst().name())
				.containsExactly("newest", "middle", "oldest");
	}

	@Test
	@DisplayName("recent honours its limit rather than reading the whole collection")
	void recentIsLimited() {
		// The collection has no TTL and only grows, which is the reason the limit is paged.
		for (int day = 1; day <= 5; day++) {
			journal.append(sectionAt("2026-08-0" + day + "T09:57:00", "day-" + day));
		}

		assertThat(journal.recent(2))
				.extracting(section -> section.entries().getFirst().name())
				.containsExactly("day-5", "day-4");
	}

	@Test
	@DisplayName("an empty journal reads as empty, not as a failure")
	void emptyJournalReadsEmpty() {
		assertThat(journal.recent(10)).isEmpty();
	}

	@Test
	@DisplayName("a day reads back its own sections, newest first, and nothing from the day before")
	void aDayReadsItsOwnSections() {
		journal.append(sectionAt("2026-08-08T16:00:00", "yesterday"));
		journal.append(sectionAt("2026-08-09T09:57:00", "morning"));
		journal.append(sectionAt("2026-08-09T15:30:00", "afternoon"));

		assertThat(journal.forDay("2026-08-09"))
				.extracting(section -> section.entries().getFirst().name())
				.containsExactly("afternoon", "morning");
	}

	@Test
	@DisplayName("a day with nothing in it reads empty rather than falling back to another day")
	void aQuietDayReadsEmpty() {
		journal.append(sectionAt("2026-08-08T16:00:00", "yesterday"));

		assertThat(journal.forDay("2026-08-09")).isEmpty();
	}

	@Test
	@DisplayName("a section round-trips with its entries and its gap note")
	void sectionRoundTrips() {
		journal.append(new AlertJournalEntity(null, "2026-08-09",
				LocalDateTime.parse("2026-08-09T09:57:00"), "READ-ONLY", "EUR",
				"resumed after 3h", List.of(new AlertJournalEntity.Entry("BUY", "Nvidia", "down 11%"))));

		AlertJournalEntity stored = journal.recent(1).getFirst();

		assertThat(stored.day()).isEqualTo("2026-08-09");
		assertThat(stored.sessionMode()).isEqualTo("READ-ONLY");
		assertThat(stored.gapNote()).isEqualTo("resumed after 3h");
		assertThat(stored.entries()).singleElement().satisfies(entry -> {
			assertThat(entry.kind()).isEqualTo("BUY");
			assertThat(entry.name()).isEqualTo("Nvidia");
			assertThat(entry.headline()).isEqualTo("down 11%");
		});
	}
}
