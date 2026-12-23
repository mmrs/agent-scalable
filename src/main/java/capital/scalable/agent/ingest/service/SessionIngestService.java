package capital.scalable.agent.ingest.service;

import java.time.Clock;
import java.util.Optional;

import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.exception.BrokerException;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.broker.service.SessionModeDetectorService.Status;
import capital.scalable.agent.ingest.entity.SessionStateEntity;
import capital.scalable.agent.ingest.model.IngestDataset;
import capital.scalable.agent.ingest.repository.SessionStateRepository;

import org.springframework.stereotype.Service;

/**
 * Checks the session's mode and stores it. Any other ingest refused for a session reason writes
 * that mode at once, so an ended session is noticed by the next read of anything.
 *
 * <p>A check that could not reach an answer is recorded as a failed ingest and leaves the stored
 * mode, with its older check time, in place: a timeout is not evidence the session changed.
 */
@Service
public class SessionIngestService {

	private final ScClient client;

	private final SessionModeDetectorService detector;

	private final SessionStateRepository repository;

	private final IngestStateService state;

	private final Clock clock;

	public SessionIngestService(ScClient client, SessionModeDetectorService detector,
			SessionStateRepository repository, IngestStateService state, Clock clock) {
		this.client = client;
		this.detector = detector;
		this.repository = repository;
		this.state = state;
		this.clock = clock;
	}

	public Status ingest() {
		this.state.attempted(IngestDataset.SESSION);
		Status status = this.detector.detect(this.client);
		if (SessionModeDetectorService.indeterminate(status)) {
			this.state.failed(IngestDataset.SESSION, status.detail());
			return status;
		}
		store(status);
		this.state.succeeded(IngestDataset.SESSION);
		return status;
	}

	/** Called by every ingest that the broker refused; a session reason is stored at once. */
	public void refused(BrokerException ex) {
		modeOf(ex).ifPresent(mode -> store(new Status(mode, null, ex.getMessage())));
	}

	static Optional<SessionMode> modeOf(BrokerException ex) {
		if (ex instanceof BrokerException.SessionExpired) {
			return Optional.of(SessionMode.NOT_LOGGED_IN);
		}
		if (ex instanceof BrokerException.NotAllowListed) {
			return Optional.of(SessionMode.NOT_ALLOWLISTED);
		}
		if (ex instanceof BrokerException.NotInstalled) {
			return Optional.of(SessionMode.NOT_INSTALLED);
		}
		return Optional.empty();
	}

	private void store(Status status) {
		this.repository.save(new SessionStateEntity(SessionStateEntity.CURRENT, status.session(),
				status.subject(), status.detail(), this.clock.instant()));
	}
}
