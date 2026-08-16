package capital.scalable.agent.reports.service;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import capital.scalable.agent.engine.model.Action;
import capital.scalable.agent.engine.model.Verdict;
import capital.scalable.agent.engine.service.WatchBandService;
import capital.scalable.agent.reports.entity.AlertJournalEntity;
import capital.scalable.agent.reports.repository.AlertJournalRepository;
import capital.scalable.agent.reports.repository.RecordingAlertJournalRepository;
import capital.scalable.agent.schedule.model.Announcement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** The journal, which is where the numbers a chat message omits are allowed to live. */
class AlertArchiveServiceTest {

	private static final LocalDateTime WHEN = LocalDateTime.parse("2026-08-10T09:57:00");

	private static Announcement sell() {
		return Announcement.of(new Verdict("US1", "ServiceNow", "NOW", Action.SELL, false,
				new BigDecimal("27"), new BigDecimal("101.86"), new BigDecimal("89.53"),
				new BigDecimal("2750.22"), new BigDecimal("332.91"), new BigDecimal("13.77"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null));
	}

	private static WatchBandService.Move move() {
		return new WatchBandService.Move("CA1", "Shopify", "SHOP", new BigDecimal("106.20"),
				new BigDecimal("100.00"), new BigDecimal("6.2"), new BigDecimal("5.0"), "USD");
	}

	@Test
	@DisplayName("a cycle's alerts are recorded with the full reading")
	void writesTheReading() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();

		new AlertArchiveService(journal).append(WHEN, List.of(sell()), List.of(), "EUR",
				"READ-ONLY", null);

		assertThat(journal.sections()).hasSize(1);
		AlertJournalEntity section = journal.sections().getFirst();
		assertThat(section.day()).isEqualTo("2026-08-10");
		assertThat(section.at()).isEqualTo(WHEN);
		assertThat(section.sessionMode()).isEqualTo("READ-ONLY");
		assertThat(section.entries()).singleElement().satisfies(entry -> {
			assertThat(entry.kind()).isEqualTo("SELL");
			assertThat(entry.name()).isEqualTo("ServiceNow");
			// The whole reading, which the Telegram message deliberately omits.
			assertThat(entry.headline()).contains("27 shares, bought around EUR 89.53 — now EUR 101.86, ");
		});
	}

	@Test
	@DisplayName("a second cycle is its own section rather than replacing the first")
	void appendsRatherThanReplacing() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();
		AlertArchiveService archive = new AlertArchiveService(journal);

		archive.append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY", null);
		archive.append(WHEN.plusMinutes(3), List.of(), List.of(move()), "EUR", "READ-ONLY", null);

		assertThat(journal.sections()).hasSize(2);
		assertThat(journal.sections().getLast().entries()).singleElement()
				.satisfies(entry -> assertThat(entry.kind()).isEqualTo("WATCH"));
	}

	@Test
	@DisplayName("a resumed cycle carries the note that explains the burst")
	void gapIsRecorded() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();

		new AlertArchiveService(journal).append(WHEN, List.of(sell()), List.of(), "EUR",
				"READ-ONLY", "No cycle completed for 14 hours.");

		// Without it, everything that drifted past its band while the agent was down reads as a
		// market event rather than as a resumed cycle.
		assertThat(journal.sections().getFirst().gapNote()).contains("14 hours");
	}

	@Test
	@DisplayName("a cycle with nothing to say records nothing at all")
	void silenceRecordsNothing() {
		RecordingAlertJournalRepository journal = new RecordingAlertJournalRepository();

		new AlertArchiveService(journal).append(WHEN, List.of(), List.of(), "EUR", "READ-ONLY", null);

		assertThat(journal.sections()).isEmpty();
	}

	@Test
	@DisplayName("a store that fails costs a warning, never the cycle")
	void failureIsContained() {
		AlertJournalRepository broken = new AlertJournalRepository() {
			@Override
			public void append(AlertJournalEntity section) {
				throw new IllegalStateException("no connection");
			}

			@Override
			public List<AlertJournalEntity> recent(int limit) {
				return List.of();
			}
		};

		// The alert has already been delivered by the time this runs; failing here would only
		// make the next cycle look overdue.
		assertThatCode(() -> new AlertArchiveService(broken)
				.append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY", null))
				.doesNotThrowAnyException();
	}
}
