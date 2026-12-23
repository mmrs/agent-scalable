package capital.scalable.agent.health.service;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.ingest.entity.SessionStateEntity;
import capital.scalable.agent.ingest.repository.SessionStateRepository;

import org.springframework.stereotype.Service;

/** The session mode as the ingest last checked it. Asks the broker nothing. */
@Service
public class StoredSessionModeService {

	/** A stored check; {@code checkedAt} is what makes a READ-ONLY claim honest. */
	public record Checked(SessionMode mode, String subject, String detail, Instant checkedAt) {
	}

	private final SessionStateRepository repository;

	public StoredSessionModeService(SessionStateRepository repository) {
		this.repository = repository;
	}

	public Optional<Checked> current() {
		return this.repository.findById(SessionStateEntity.CURRENT)
				.filter(stored -> Objects.nonNull(stored.mode()))
				.map(stored -> new Checked(stored.mode(), stored.subject(), stored.detail(), stored.checkedAt()));
	}

	/** UNKNOWN when nothing was ever checked: no check, no claim. */
	public SessionMode mode() {
		return current().map(Checked::mode).orElse(SessionMode.UNKNOWN);
	}
}
