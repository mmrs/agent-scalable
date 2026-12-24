package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.engine.model.Holding;
import capital.scalable.agent.engine.model.WatchItem;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.portfolio.repository.PortfolioSnapshotRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the stored snapshot round-trips whole, and a missing figure stays missing")
class SnapshotStoreServiceTest {

	private static final String DATABASE = "agent_portfolio_snapshot_test";

	private static final Instant AT = Instant.parse("2026-12-19T10:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static SnapshotStoreService store;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		store = new SnapshotStoreService(mongo.repository(PortfolioSnapshotRepository.class));
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void empty() {
		mongo.emptyDatabase();
	}

	private static final Holding APPLE = new Holding("US0378331005", "Apple", "AAPL", new BigDecimal("3"),
			new BigDecimal("201.15"), new BigDecimal("150.00"), "EUR", new BigDecimal("199.80"),
			new BigDecimal("603.45"), false);

	private static final WatchItem NVIDIA = new WatchItem("US67066G1040", "NVIDIA", "NVDA",
			new BigDecimal("120.5"), "EUR", true, null);

	@Test
	@DisplayName("nothing stored reads as empty, never as a zero portfolio")
	void emptyStore() {
		assertThat(store.latest()).isEmpty();
	}

	@Test
	@DisplayName("holdings, watchlist and totals read back exactly, decimals unrounded")
	void roundTrip() {
		store.replace(new StoredSnapshot(AT, "EUR", List.of(APPLE), List.of(NVIDIA), new BigDecimal("10000.01"),
				new BigDecimal("500.5"), List.of("XX0000000000"), List.of("one issue"), 4));

		StoredSnapshot read = store.latest().orElseThrow();
		assertThat(read.holdings()).containsExactly(APPLE);
		assertThat(read.watchlist()).containsExactly(NVIDIA);
		assertThat(read.total()).isEqualByComparingTo("10000.01");
		assertThat(read.cash()).isEqualByComparingTo("500.5");
		assertThat(read.unpricedIsins()).containsExactly("XX0000000000");
		assertThat(read.issues()).containsExactly("one issue");
		assertThat(read.brokerCalls()).isEqualTo(4);
	}

	@Test
	@DisplayName("a failed cash read is stored absent, not zero, and the next read replaces the whole")
	void absentStaysAbsent() {
		store.replace(new StoredSnapshot(AT, "EUR", List.of(APPLE), List.of(NVIDIA), new BigDecimal("1"),
				new BigDecimal("2"), List.of(), List.of(), 4));
		store.replace(new StoredSnapshot(AT.plusSeconds(60), "EUR", List.of(APPLE), List.of(), null, null,
				List.of(), List.of(), 2));

		StoredSnapshot read = store.latest().orElseThrow();
		assertThat(read.cash()).isNull();
		assertThat(read.total()).isNull();
		assertThat(read.watchlist()).isEmpty();
		assertThat(read.observedAt()).isEqualTo(AT.plusSeconds(60));
	}
}
