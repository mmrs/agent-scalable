package capital.scalable.agent.ingest.service;

import java.util.function.Supplier;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;

import org.springframework.stereotype.Service;

/**
 * The operator-requested history backfills, which read the broker on request. Holds the client so
 * the tools that ask for them do not.
 */
@Service
public class IngestBackfillService {

	private final ScClient client;

	private final IncomeBackfillService income;

	private final CashFlowBackfillService cash;

	private final RateLimitBreakerService breaker;

	private final SessionIngestService session;

	public IngestBackfillService(ScClient client, IncomeBackfillService income, CashFlowBackfillService cash,
			RateLimitBreakerService breaker, SessionIngestService session) {
		this.client = client;
		this.income = income;
		this.cash = cash;
		this.breaker = breaker;
		this.session = session;
	}

	public IncomeBackfillService.Seeded seedIncome() {
		return read(() -> this.income.seed(this.client));
	}

	public CashFlowBackfillService.Seeded seedCash() {
		return read(() -> this.cash.seed(this.client));
	}

	/** Not sent during the pause after a refusal, and an ended session is stored at once. */
	private <T> T read(Supplier<T> backfill) {
		this.breaker.refuseIfOpen();
		try {
			return backfill.get();
		}
		catch (BrokerException ex) {
			this.session.refused(ex);
			throw ex;
		}
	}
}
