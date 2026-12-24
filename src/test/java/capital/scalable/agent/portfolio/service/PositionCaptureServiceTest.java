package capital.scalable.agent.portfolio.service;

import java.util.Set;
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
import capital.scalable.agent.portfolio.entity.PositionEntity;
import capital.scalable.agent.portfolio.repository.PositionRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("position capture: the stored rows are the last cycle's holdings, with the broker's cost")
class PositionCaptureServiceTest {

	private static final Instant AT = Instant.parse("2026-12-02T10:00:00Z");

	private static MongoTestSupport.Handle mongo;

	private static PositionRepository repository;

	private PositionCaptureService capture;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo("agent_position_capture_test");
		repository = mongo.repository(PositionRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void setUp() {
		mongo.emptyDatabase();
		this.capture = new PositionCaptureService(repository);
	}

	private static Holding holding(String isin, String price, String cost) {
		return new Holding(isin, isin, null, new BigDecimal("2"), new BigDecimal(price), new BigDecimal(cost), "EUR");
	}

	@Test
	@DisplayName("a stored position answers the engine's own gain, as the broker's cost gives it")
	void keepsTheBrokersCost() {
		this.capture.capture(List.of(holding("A", "12", "10")), Set.of(), true, AT);

		Holding back = PositionCaptureService.holdingOf(repository.findById("A").orElseThrow());
		assertThat(back.unrealizedAbsolute()).isEqualByComparingTo("4");
		assertThat(back.unrealizedPercent()).isEqualByComparingTo("20");
	}

	@Test
	@DisplayName("a complete read drops a closed position; a faulty one keeps it")
	void dropsOnlyOnACompleteRead() {
		this.capture.capture(List.of(holding("A", "12", "10"), holding("B", "5", "4")), Set.of(), true, AT);

		this.capture.capture(List.of(holding("A", "13", "10")), Set.of(), false, AT);
		assertThat(repository.findAll()).extracting(PositionEntity::isin).containsExactlyInAnyOrder("A", "B");

		this.capture.capture(List.of(holding("A", "13", "10")), Set.of(), true, AT);
		assertThat(repository.findAll()).extracting(PositionEntity::isin).containsExactly("A");
	}

	@Test
	@DisplayName("a holding without a price keeps its row while a sold one goes")
	void anUnpricedHoldingHidesNoSale() {
		this.capture.capture(List.of(holding("A", "12", "10"), holding("B", "5", "4"), holding("C", "5", "4")), Set.of(), true, AT);

		this.capture.capture(List.of(holding("A", "13", "10")), Set.of("B"), true, AT);

		assertThat(this.repository.findAll()).extracting(PositionEntity::isin).containsExactlyInAnyOrder("A", "B");
	}
}
