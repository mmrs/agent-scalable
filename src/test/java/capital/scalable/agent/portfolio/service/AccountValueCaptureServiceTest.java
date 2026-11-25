package capital.scalable.agent.portfolio.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Objects;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.MongoTestSupport;
import capital.scalable.agent.config.AccountValueProperties;
import capital.scalable.agent.portfolio.entity.AccountValueEntity;
import capital.scalable.agent.portfolio.entity.AccountValueEntity.Source;
import capital.scalable.agent.portfolio.repository.AccountValueRepository;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("account value capture: every cycle overwrites the day, so it ends on the last total")
class AccountValueCaptureServiceTest {

	private static final String DATABASE = "agent_account_value_capture_test";

	private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

	private static final LocalDate DAY = LocalDate.of(2026, 11, 25);

	private static MongoTestSupport.Handle mongo;

	private static AccountValueRepository repository;

	private Boolean enabled;

	private AccountValueCaptureService capture;

	@BeforeAll
	static void connect() {
		mongo = MongoTestSupport.connectTo(DATABASE);
		repository = mongo.repository(AccountValueRepository.class);
	}

	@AfterAll
	static void cleanUp() {
		if (Objects.nonNull(mongo)) {
			mongo.close();
		}
	}

	@BeforeEach
	void setUp() {
		mongo.dropDatabase();
		this.enabled = true;
		this.capture = new AccountValueCaptureService(repository, BERLIN,
				() -> new AccountValueProperties(this.enabled));
	}

	private static Instant at(LocalDate day, int hour, int minute) {
		return day.atTime(hour, minute).atZone(BERLIN).toInstant();
	}

	private boolean see(String total, Instant at) {
		return this.capture.capture("EUR", new BigDecimal(total), BigDecimal.ZERO, at);
	}

	private static BigDecimal kept(LocalDate day) {
		return repository.findById(AccountValueEntity.idOf(day.toString(), Source.OBSERVED))
				.orElseThrow().total().bigDecimalValue();
	}

	@Test
	@DisplayName("each cycle overwrites the day's row, after hours included")
	void lastTotalWins() {
		assertThat(see("100", at(DAY, 10, 0))).isTrue();
		assertThat(see("101", at(DAY, 10, 1))).isTrue();
		assertThat(see("130", at(DAY, 23, 40))).isTrue();

		assertThat(repository.count()).isEqualTo(1);
		assertThat(kept(DAY)).isEqualByComparingTo("130");
	}

	@Test
	@DisplayName("the day is the market zone's civil date, not the instant's UTC date")
	void civilDateInTheMarketZone() {
		// 00:30 in Berlin is still the previous day in UTC.
		see("200", at(DAY.plusDays(1), 0, 30));

		assertThat(kept(DAY.plusDays(1))).isEqualByComparingTo("200");
		assertThat(repository.findById(AccountValueEntity.idOf(DAY.toString(), Source.OBSERVED)))
				.isEmpty();
	}

	@Test
	@DisplayName("no total from the broker, or switched off, writes nothing")
	void nothingToKeep() {
		assertThat(this.capture.capture("EUR", null, null, at(DAY, 10, 0))).isFalse();
		this.enabled = false;
		assertThat(see("100", at(DAY, 10, 0))).isFalse();

		assertThat(repository.count()).isZero();
	}
}
