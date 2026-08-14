package capital.scalable.agent.schedule;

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
import capital.scalable.agent.reports.service.AlertArchiveService;
import capital.scalable.agent.schedule.model.Announcement;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One cycle leaves one timestamped section in the journal.
 *
 * <p>The cycle announces verdicts and watchlist moves through two separate consumers. Journalling
 * from inside each produced two `## HH:MM` headings for a single cycle, which reads back as two
 * events at the same minute — precisely the confusion the journal exists to prevent, since its
 * other job is making a burst legible as one cycle rather than a market move.
 */
class JournalWritesOneSectionPerCycleTest {

	private static Verdict verdict() {
		return new Verdict("US1", "ServiceNow", "NOW", Action.SELL, false,
				new BigDecimal("27"), new BigDecimal("101.86"), new BigDecimal("89.53"),
				new BigDecimal("2750.22"), new BigDecimal("332.91"), new BigDecimal("13.77"),
				new BigDecimal("7.0"), new BigDecimal("-10.0"), null, null, null,
				Verdict.Toward.PAST_SELL_LEVEL, null);
	}

	private static WatchBandService.Move move() {
		return new WatchBandService.Move("CA1", "Shopify", "SHOP", new BigDecimal("106.20"),
				new BigDecimal("100.00"), new BigDecimal("6.2"), new BigDecimal("5.0"), "USD");
	}

	@Test
	@DisplayName("verdicts and moves from one cycle share a single section")
	void oneCycleOneSection(@TempDir Path root) throws Exception {
		LocalDateTime when = LocalDateTime.parse("2026-08-10T09:57:00");

		new AlertArchiveService(root).append(when, List.of(Announcement.of(verdict())),
				List.of(move()), "EUR", "READ-ONLY", null);

		String text = Files.readString(root.resolve("alerts").resolve("2026-08-10.md"));
		assertThat(text.lines().filter(line -> line.startsWith("## ")).count())
				.as("one cycle must not read back as two events")
				.isEqualTo(1);
		assertThat(text).contains("- **SELL** — ServiceNow").contains("- **WATCH** — Shopify");
	}

	@Test
	@DisplayName("a cycle after an outage explains itself in the file")
	void resumedCycleExplainsTheBurst(@TempDir Path root) throws Exception {
		// The note is generated from the cycle's own missed count. It was passed as a literal null
		// in the first version, so the explanation could never appear — the feature existed in the
		// archive and was unreachable from the only thing that calls it.
		LocalDateTime when = LocalDateTime.parse("2026-08-10T09:57:00");

		new AlertArchiveService(root).append(when, List.of(Announcement.of(verdict())), List.of(),
				"EUR", "READ-ONLY", "2607 cycle(s) were missed during market hours before this one.");

		String text = Files.readString(root.resolve("alerts").resolve("2026-08-10.md"));
		assertThat(text).contains("Resuming after a gap").contains("2607 cycle(s)");
		assertThat(text.indexOf("Resuming after a gap")).isLessThan(text.indexOf("- **SELL**"));
	}
}
