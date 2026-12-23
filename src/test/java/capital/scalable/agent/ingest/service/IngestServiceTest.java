package capital.scalable.agent.ingest.service;

import static org.mockito.Mockito.when;
import static org.mockito.Mockito.mock;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;
import capital.scalable.agent.schedule.service.SnapshotCaptureService;
import capital.scalable.agent.broker.client.CommandGuard;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.ingest.IngestFixtures;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.portfolio.model.StoredSnapshot;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;

import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.core.convert.support.ConfigurableConversionService;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("a refresh is coalesced: within the floor, while running or while rate-limited, the store answers")
class IngestServiceTest {

	private static final String DATABASE = "agent_ingest_service_test";

	private static final Path FIXTURES = Path.of("tests", "fixtures").toAbsolutePath().normalize();

	private static final CommandGuard GUARD = new CommandGuard(List.of("login", "logout", "broker trade"),
			List.of("whoami", "broker holdings", "broker watchlist", "broker overview", "broker cash-breakdown"));

	private static final SnapshotCaptureService CAPTURES = mock(SnapshotCaptureService.class);

	private static final Instant T0 = Instant.parse("2026-12-19T10:00:00Z");

	private static final MockEnvironment ENVIRONMENT = environment();

	/** Spring Boot's own conversions, which read "30s" as a duration as the running application does. */
	private static MockEnvironment environment() {
		MockEnvironment environment = new MockEnvironment().withProperty("agent.ingest-floor.snapshot", "30s");
		environment.setConversionService((ConfigurableConversionService) ApplicationConversionService.getSharedInstance());
		return environment;
	}

	private static IngestService service(IngestFixtures fixtures, SnapshotIngestService snapshot,
			RateLimitBreakerService breaker, Instant now) {
		return new IngestService(snapshot, CAPTURES, fixtures.session, null, fixtures.state, breaker, ENVIRONMENT,
				Clock.fixed(now, ZoneOffset.UTC));
	}

	private static RateLimitBreakerService closed() {
		return new RateLimitBreakerService(Duration.ofMinutes(15), Clock.fixed(T0, ZoneOffset.UTC));
	}

	@Test
	@DisplayName("a second request within the floor reads nothing and names the stored copy")
	void secondPressCostsNothing() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, Clock.fixed(T0, ZoneOffset.UTC))) {
			fixtures.reset();
			IngestService first = service(fixtures, fixtures.snapshot, closed(), T0);
			clearInvocations(CAPTURES);
			assertThat(first.refresh(IngestDataset.SNAPSHOT).read()).isTrue();
			verify(CAPTURES).captureStored();
			long afterFirst = client.invocationCount();

			IngestService.Outcome second = service(fixtures, fixtures.snapshot, closed(), T0.plusSeconds(10))
					.refresh(IngestDataset.SNAPSHOT);

			assertThat(second.read()).isFalse();
			assertThat(second.note()).contains("floor");
			assertThat(second.lastSuccess()).isEqualTo(T0);
			assertThat(client.invocationCount()).isEqualTo(afterFirst);
		}
	}

	@Test
	@DisplayName("past the floor the broker is read again")
	void afterTheFloorItReads() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, Clock.fixed(T0, ZoneOffset.UTC))) {
			fixtures.reset();
			service(fixtures, fixtures.snapshot, closed(), T0).refresh(IngestDataset.SNAPSHOT);
			long afterFirst = client.invocationCount();

			IngestService.Outcome later = service(fixtures, fixtures.snapshot, closed(), T0.plusSeconds(31))
					.refresh(IngestDataset.SNAPSHOT);

			assertThat(later.read()).isTrue();
			assertThat(client.invocationCount()).isGreaterThan(afterFirst);
		}
	}

	@Test
	@DisplayName("while the breaker is open nothing is read, and the reply says when reads resume")
	void openBreakerRefuses() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, Clock.fixed(T0, ZoneOffset.UTC))) {
			fixtures.reset();
			RateLimitBreakerService breaker = closed();
			breaker.trip();

			IngestService.Outcome refused = service(fixtures, fixtures.snapshot, breaker, T0)
					.refresh(IngestDataset.SNAPSHOT);

			assertThat(refused.read()).isFalse();
			assertThat(refused.note()).contains("rate-limited").contains("resume");
			assertThat(client.invocationCount()).isZero();
		}
	}

	/** Refuses the way the broker does when the account has been read too often. */
	private static final class RateLimitedIngest extends SnapshotIngestService {

		private RateLimitedIngest() {
			super(null, null, null, null, null, null, null, null, "EUR", null);
		}

		@Override
		public StoredSnapshot ingest() {
			throw new BrokerException.RateLimited("backend rate limit exceeded");
		}
	}

	@Test
	@DisplayName("a refusal for rate starts the cool-off, so the next request is refused without a read")
	void refusalTripsTheBreaker() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, Clock.fixed(T0, ZoneOffset.UTC))) {
			fixtures.reset();
			RateLimitBreakerService breaker = closed();
			IngestService service = service(fixtures, new RateLimitedIngest(), breaker, T0);

			IngestService.Outcome first = service.refresh(IngestDataset.SNAPSHOT);

			assertThat(first.read()).isFalse();
			assertThat(first.note()).contains("rate");
			assertThat(breaker.isOpen()).isTrue();
			assertThat(service.refresh(IngestDataset.SNAPSHOT).note()).contains("resume");
		}
	}

	@Test
	@DisplayName("a transactions read that failed, or had nothing to read, is never reported as read")
	void transactionsFailureIsSaid() {
		ScClient client = ScClient.offline(GUARD, FIXTURES);
		try (IngestFixtures fixtures = new IngestFixtures(DATABASE, client, Clock.fixed(T0, ZoneOffset.UTC))) {
			fixtures.reset();
			TradeHistorySyncScheduleService transactions = mock(TradeHistorySyncScheduleService.class);
			when(transactions.read()).thenThrow(new BrokerException("no answer")).thenReturn(false).thenReturn(true);
			IngestService service = new IngestService(fixtures.snapshot, CAPTURES, fixtures.session, transactions, fixtures.state,
					closed(), ENVIRONMENT, Clock.fixed(T0, ZoneOffset.UTC));

			IngestService.Outcome failed = service.refresh(IngestDataset.TRANSACTIONS);
			assertThat(failed.read()).isFalse();
			assertThat(failed.note()).contains("no answer");
			assertThat(service.refresh(IngestDataset.TRANSACTIONS).read()).as("nothing to read").isFalse();
			assertThat(service.refresh(IngestDataset.TRANSACTIONS).read()).isTrue();
		}
	}
}
