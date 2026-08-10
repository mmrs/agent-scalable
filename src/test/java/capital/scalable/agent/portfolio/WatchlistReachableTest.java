package capital.scalable.agent.portfolio;

import capital.scalable.agent.schedule.service.MonitorCycle;
import capital.scalable.agent.schedule.service.MonitorSchedule;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The watchlist was implemented, tested, and unreachable: nothing called it, so 62 instruments the
 * user asked to be told about would never have produced a single alert — with no error to notice.
 *
 * <p>{@code FeatureSurfaceTest} could not catch this, because it enumerates tools and this is a
 * behaviour inside one. These tests exist because that blind spot is real.
 */
@SpringBootTest(
		classes = capital.scalable.agent.AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.MOCK,
		properties = {
				"agent.security.token=test-token-that-is-long-enough-32ch",
				"agent.broker.fixtures=tests/fixtures",
				"agent.monitor.enabled=true",
				"spring.autoconfigure.exclude="
						+ "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration,"
						+ "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration",
		})
class WatchlistReachableTest {

	@Autowired
	private PortfolioService portfolio;

	@Autowired
	private MonitorSchedule schedule;

	@Test
	@DisplayName("the snapshot reads the watchlist, not only the holdings")
	void snapshotCarriesWatchlist() {
		assertThat(this.portfolio.snapshot().watchlist())
				.as("the watchlist never reached the engine")
				.isNotEmpty();
	}

	@Test
	@DisplayName("watch items carry a price to compare against")
	void watchItemsArePriced() {
		assertThat(this.portfolio.snapshot().watchlist())
				.anySatisfy(item -> assertThat(item.price()).isNotNull());
	}

	@Test
	@DisplayName("a cycle evaluates the watchlist, and the first run seeds it silently")
	void cycleSeedsWatchlist() {
		// Silent on the first sighting, exactly like a held position: a first price has crossed
		// nothing.
		MonitorCycle.Outcome first = this.schedule.runOnce(true);

		assertThat(first.ran()).isTrue();
		assertThat(first.watchMoves()).isZero();
	}

	@Test
	@DisplayName("an unchanged watchlist stays quiet on later cycles")
	void unchangedWatchlistIsQuiet() {
		this.schedule.runOnce(true);
		this.schedule.runOnce(true);

		assertThat(this.schedule.runOnce(true).watchMoves()).isZero();
	}

	@Test
	@DisplayName("the cycle outcome reports watch moves separately from verdict alerts")
	void watchMovesAreCountedSeparately() {
		// A watchlist name has no cost basis, so folding it into the alert count would conflate
		// "this moved" with "this crossed your sell line".
		MonitorCycle.Outcome outcome = this.schedule.runOnce(true);

		assertThat(outcome.watchMoves()).isNotNegative();
		assertThat(outcome.evaluated()).isPositive();
	}
}
