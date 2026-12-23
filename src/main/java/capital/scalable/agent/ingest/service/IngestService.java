package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;

import capital.scalable.agent.schedule.service.SnapshotCaptureService;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionModeDetectorService.Status;
import capital.scalable.agent.ingest.entity.IngestStateEntity;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.schedule.service.RateLimitBreakerService;
import capital.scalable.agent.ingest.service.TradeHistorySyncScheduleService;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

/**
 * A person's request for an immediate read of one dataset. Coalesced: a read already running, or one
 * that succeeded within the dataset's floor, answers with what is stored instead of reading again,
 * and an open rate-limit cool-off refuses outright. Two presses cost one broker read.
 */
@Service
public class IngestService {

	/** What a request came to: whether the broker was read, and why or why not. */
	public record Outcome(IngestDataset dataset, boolean read, String note, Instant lastSuccess) {
	}

	private final SnapshotIngestService snapshot;

	private final SnapshotCaptureService captures;

	private final SessionIngestService session;

	private final TradeHistorySyncScheduleService transactions;

	private final IngestStateService state;

	private final RateLimitBreakerService breaker;

	private final Environment environment;

	private final Clock clock;

	private final Map<IngestDataset, ReentrantLock> running = new EnumMap<>(IngestDataset.class);

	public IngestService(SnapshotIngestService snapshot, SnapshotCaptureService captures, SessionIngestService session,
			TradeHistorySyncScheduleService transactions, IngestStateService state,
			RateLimitBreakerService breaker, Environment environment, Clock clock) {
		this.snapshot = snapshot;
		this.captures = captures;
		this.session = session;
		this.transactions = transactions;
		this.state = state;
		this.breaker = breaker;
		this.environment = environment;
		this.clock = clock;
		for (IngestDataset dataset : IngestDataset.values()) {
			this.running.put(dataset, new ReentrantLock());
		}
	}

	public Outcome refresh(IngestDataset dataset) {
		Instant last = this.state.state(dataset).map(IngestStateEntity::lastSuccess).orElse(null);
		if (this.breaker.isOpen()) {
			return new Outcome(dataset, false, "refused: the broker rate-limited the agent; reads resume in "
					+ this.breaker.secondsRemaining() + "s", last);
		}
		ReentrantLock lock = this.running.get(dataset);
		if (running(dataset) || !lock.tryLock()) {
			return new Outcome(dataset, false, "a read is already running; the stored copy stands", last);
		}
		try {
			Duration floor = this.environment.getProperty(floorKey(dataset), Duration.class, Duration.ZERO);
			if (Objects.nonNull(last) && Duration.between(last, this.clock.instant()).compareTo(floor) < 0) {
				return new Outcome(dataset, false, "read " + Duration.between(last, this.clock.instant()).toSeconds()
						+ "s ago, within the " + floor.toSeconds() + "s floor; the stored copy stands", last);
			}
			Optional<String> unread = read(dataset);
			if (unread.isPresent()) {
				return new Outcome(dataset, false, unread.get(), last);
			}
			return new Outcome(dataset, true, "read now",
					this.state.state(dataset).map(IngestStateEntity::lastSuccess).orElse(null));
		}
		catch (BrokerException.RateLimited ex) {
			if (ex.isRefusal()) {
				this.breaker.trip();
			}
			return new Outcome(dataset, false, (ex.isRefusal() ? "refused by the broker for rate: "
					: "not read, the broker asked for a pause: ") + ex.getMessage(), last);
		}
		catch (RuntimeException ex) {
			return new Outcome(dataset, false, "read failed: " + ex.getMessage(), last);
		}
		finally {
			lock.unlock();
		}
	}

	/** Whether a schedule or a manual cycle is reading it now. */
	private boolean running(IngestDataset dataset) {
		return switch (dataset) {
			case SNAPSHOT -> this.snapshot.isRunning();
			case TRANSACTIONS -> this.transactions.isRunning();
			case SESSION -> false;   // one short call; two at once cost nothing
		};
	}

	/** Reads the dataset; a reason when nothing new was stored, and an exception when the read failed. */
	private Optional<String> read(IngestDataset dataset) {
		return switch (dataset) {
			case SNAPSHOT -> {
				this.snapshot.ingest();
				this.captures.captureStored();
				yield Optional.empty();
			}
			case SESSION -> {
				Status status = this.session.ingest();
				yield SessionModeDetectorService.indeterminate(status)
						? Optional.of("the check reached no answer: " + status.detail()) : Optional.empty();
			}
			case TRANSACTIONS -> this.transactions.read() ? Optional.empty()
					: Optional.of("not read: trade caching is off or there is no broker to ask");
		};
	}

	private static String floorKey(IngestDataset dataset) {
		return "agent.ingest-floor." + dataset.name().toLowerCase(Locale.ROOT);
	}
}
