package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.engine.service.ExtremeTrackerService;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The behaviour every repository implementation must share.
 *
 * <p>Written once and inherited, so each MongoDB adapter is held to one shared definition of
 * store behaviour. A store that differs subtly from what the rest of the suite assumes would
 * make that suite an opinion rather than a check.
 */
public abstract class RepositoryContract {

	protected abstract AlertStateRepository alertState();

	protected abstract CycleStateRepository cycleState();

	protected abstract ExtremeStateRepository extremeState();

	@Test
	@DisplayName("an unwritten extreme state loads empty, never null")
	void unwrittenExtremesAreEmpty() {
		assertThat(extremeState().load()).isEmpty();
	}

	@Test
	@DisplayName("saved extremes come back, figures exact")
	void extremesRoundTrip() {
		ExtremeStateRepository repository = extremeState();
		Instant when = Instant.parse("2026-08-10T10:00:00Z");
		repository.save(Map.of(), Map.of("US1", new ExtremeTrackerService.Extreme(
				new BigDecimal("150.10"), when, new BigDecimal("98.7"), when)));

		var loaded = repository.load();
		assertThat(loaded).containsKey("US1");
		assertThat(loaded.get("US1").high()).isEqualByComparingTo("150.10");
		assertThat(loaded.get("US1").low()).isEqualByComparingTo("98.7");
		assertThat(loaded.get("US1").whenHigh()).isEqualTo(when);
	}

	@Test
	@DisplayName("saving extremes replaces — a pruned instrument stays forgotten")
	void extremesSaveReplaces() {
		ExtremeStateRepository repository = extremeState();
		Instant when = Instant.parse("2026-08-10T10:00:00Z");
		var record = new ExtremeTrackerService.Extreme(
				BigDecimal.ONE, when, BigDecimal.ONE, when);
		Map<String, ExtremeTrackerService.Extreme> both = Map.of("A", record, "B", record);
		repository.save(Map.of(), both);
		repository.save(both, Map.of("A", record));

		assertThat(repository.load()).containsOnlyKeys("A");
	}

	@Test
	@DisplayName("an unwritten alert state loads as fresh, so the first cycle seeds silently")
	void unwrittenAlertStateIsFresh() {
		assertThat(alertState().load().isFresh()).isTrue();
	}

	@Test
	@DisplayName("saved readings come back")
	void readingsRoundTrip() {
		AlertStateRepository repository = alertState();
		repository.save(AlertState.of(
				Map.of(new AlertKey("ISIN", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		AlertState loaded = repository.load();
		assertThat(loaded.isFresh()).isFalse();
		// Compared by value, not by equals: BigDecimal.equals is scale-sensitive and a store
		// that round-trips 12.5 as 12.50 is not wrong, only differently scaled.
		assertThat(loaded.last(new AlertKey("ISIN", AlertKey.Kind.SELL)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("12.5"));
	}

	@Test
	@DisplayName("watch anchors and dotted identifiers round-trip like any other reading")
	void watchAnchorsRoundTrip() {
		AlertStateRepository repository = alertState();
		repository.save(AlertState.of(Map.of(
				new AlertKey("BRK.B", AlertKey.Kind.WATCHANCHOR), new BigDecimal("412.87"),
				new AlertKey("ISIN", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		AlertState loaded = repository.load();
		assertThat(loaded.last(new AlertKey("BRK.B", AlertKey.Kind.WATCHANCHOR)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("412.87"));
		assertThat(loaded.last(new AlertKey("ISIN", AlertKey.Kind.SELL)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("12.5"));
	}

	@Test
	@DisplayName("a loaded state is a copy — mutating it does not change what is stored")
	void loadReturnsACopy() {
		AlertStateRepository repository = alertState();
		repository.save(AlertState.of(
				Map.of(new AlertKey("ISIN", AlertKey.Kind.SELL), new BigDecimal("12.5"))));

		repository.load().record(new AlertKey("ISIN", AlertKey.Kind.SELL), new BigDecimal("99"));

		assertThat(repository.load().last(new AlertKey("ISIN", AlertKey.Kind.SELL)))
				.hasValueSatisfying(value -> assertThat(value).isEqualByComparingTo("12.5"));
	}

	@Test
	@DisplayName("saving replaces rather than merges, so a removed key stays removed")
	void saveReplaces() {
		AlertStateRepository repository = alertState();
		repository.save(AlertState.of(Map.of(
				new AlertKey("A", AlertKey.Kind.SELL), BigDecimal.ONE,
				new AlertKey("B", AlertKey.Kind.SELL), BigDecimal.TEN)));
		repository.save(AlertState.of(Map.of(new AlertKey("A", AlertKey.Kind.SELL), BigDecimal.ONE)));

		assertThat(repository.load().last(new AlertKey("B", AlertKey.Kind.SELL))).isEmpty();
	}

	@Test
	@DisplayName("no cycle has completed until one is recorded")
	void noCycleInitially() {
		CycleStateRepository repository = cycleState();
		assertThat(repository.lastCompleted()).isEmpty();
		assertThat(repository.count()).isZero();
	}

	@Test
	@DisplayName("a recorded cycle is readable, and the count advances")
	void cycleRoundTrips() {
		CycleStateRepository repository = cycleState();
		Instant when = Instant.parse("2026-08-09T10:15:30Z");
		repository.recordCompleted(when);

		assertThat(repository.lastCompleted()).contains(when);
		assertThat(repository.count()).isEqualTo(1);
	}

	@Test
	@DisplayName("the most recent cycle wins, and the gap is measurable")
	void lastCycleWins() {
		CycleStateRepository repository = cycleState();
		Instant earlier = Instant.parse("2026-08-09T10:00:00Z");
		Instant later = Instant.parse("2026-08-09T10:30:00Z");
		repository.recordCompleted(earlier);
		repository.recordCompleted(later);

		assertThat(repository.lastCompleted()).contains(later);
		assertThat(repository.count()).isEqualTo(2);
	}
}
