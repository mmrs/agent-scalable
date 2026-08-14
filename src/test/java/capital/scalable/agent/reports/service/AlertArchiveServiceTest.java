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
import capital.scalable.agent.schedule.model.Announcement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** The local journal, which is where the numbers a chat message omits are allowed to live. */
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
	@DisplayName("a cycle's alerts are appended with the full reading")
	void writesTheReading(@TempDir Path root) throws Exception {
		new AlertArchiveService(root).append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY", null);

		String text = Files.readString(root.resolve("alerts").resolve("2026-08-10.md"));
		assertThat(text).contains("# Alerts — Monday, 10 August 2026");
		assertThat(text).contains("## 09:57");
		assertThat(text).contains("- **SELL** — ServiceNow");
		// The amounts a Telegram message must never carry are exactly what this file is for.
		assertThat(text).contains("27 shares, bought around EUR 89.53 — now EUR 101.86, "
				+ "up 13.8% (+332.91 EUR). Past your +7% take-profit line.");
	}

	@Test
	@DisplayName("a second cycle appends rather than replacing, and repeats no header")
	void appendsWithoutRepeatingTheHeader(@TempDir Path root) throws Exception {
		AlertArchiveService archive = new AlertArchiveService(root);
		archive.append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY", null);
		archive.append(WHEN.plusMinutes(3), List.of(), List.of(move()), "EUR", "READ-ONLY", null);

		String text = Files.readString(root.resolve("alerts").resolve("2026-08-10.md"));
		assertThat(text).containsOnlyOnce("# Alerts —");
		assertThat(text).contains("## 09:57").contains("## 10:00");
		assertThat(text).contains("- **WATCH** — Shopify");
	}

	@Test
	@DisplayName("a resumed cycle explains the burst before listing it")
	void gapIsExplainedFirst(@TempDir Path root) throws Exception {
		new AlertArchiveService(root).append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY",
				"2607 cycle(s) missed during market hours; last cycle 4d ago.");

		String text = Files.readString(root.resolve("alerts").resolve("2026-08-10.md"));
		assertThat(text.indexOf("Resuming after a gap"))
				.as("the explanation must precede the alerts it explains")
				.isLessThan(text.indexOf("- **SELL**"));
	}

	@Test
	@DisplayName("a cycle with nothing to say writes no file at all")
	void silenceWritesNothing(@TempDir Path root) {
		new AlertArchiveService(root).append(WHEN, List.of(), List.of(), "EUR", "READ-ONLY", null);

		assertThat(root.resolve("alerts")).doesNotExist();
	}

	@Test
	@DisplayName("an unwritable journal costs a warning, never the cycle")
	void failureIsContained(@TempDir Path root) throws Exception {
		// The alert is delivered before this runs; failing here would only make the next cycle
		// look overdue.
		Path blocked = root.resolve("blocked");
		Files.writeString(blocked, "not a directory");

		assertThatCode(() -> new AlertArchiveService(blocked)
				.append(WHEN, List.of(sell()), List.of(), "EUR", "READ-ONLY", null))
				.doesNotThrowAnyException();
	}
}
