package capital.scalable.agent.research.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import capital.scalable.agent.health.service.StoredSessionModeService;
import capital.scalable.agent.research.entity.ResearchEntity;
import capital.scalable.agent.research.model.ResearchKind;
import capital.scalable.agent.research.repository.ResearchRepository;

import org.springframework.stereotype.Service;

import tools.jackson.databind.ObjectMapper;

/**
 * Keeps the results of model-backed runs. A tool call stores the findings it was given; the schedule
 * that started the run then stamps who produced them, or stores a failure row when none arrived.
 */
@Service
public class ResearchStoreService {

	private final ResearchRepository repository;

	private final StoredSessionModeService session;

	private final ObjectMapper json;

	private final Clock clock;

	private final ZoneId zone;

	public ResearchStoreService(ResearchRepository repository, StoredSessionModeService session,
			ObjectMapper json, Clock clock, ZoneId localZone) {
		this.repository = repository;
		this.session = session;
		this.json = json;
		this.clock = clock;
		this.zone = localZone;
	}

	/** Stores a successful run's findings, stamped with the session mode as last checked. */
	public ResearchEntity store(ResearchKind kind, Object findings, String agentMode) {
		StoredSessionModeService.Checked checked = this.session.current().orElse(null);
		Instant now = this.clock.instant();
		return this.repository.save(new ResearchEntity(UUID.randomUUID().toString(), kind, today().toString(),
				now, ResearchEntity.OK, null, null, null, null,
				Objects.isNull(checked) ? "UNKNOWN" : checked.mode().label(), agentMode,
				Objects.isNull(checked) ? null : checked.checkedAt(), this.json.writeValueAsString(findings)));
	}

	/** Records a run that ended without a result, with the reason a person will read. */
	public ResearchEntity fail(ResearchKind kind, String reason, String provider, String model, String effort,
			String agentMode) {
		StoredSessionModeService.Checked checked = this.session.current().orElse(null);
		return this.repository.save(new ResearchEntity(UUID.randomUUID().toString(), kind, today().toString(),
				this.clock.instant(), ResearchEntity.FAILED, reason, provider, model, effort,
				Objects.isNull(checked) ? "UNKNOWN" : checked.mode().label(), agentMode,
				Objects.isNull(checked) ? null : checked.checkedAt(), null));
	}

	/** Whether a run stored a result since {@code since}: the proof a model-backed run did its work. */
	public Optional<ResearchEntity> storedSince(ResearchKind kind, Instant since) {
		return this.repository.findFirstByKindAndStatusAndProducedAtGreaterThanEqualOrderByProducedAtDesc(
				kind, ResearchEntity.OK, since);
	}

	/** Names who produced the result a scheduled run just stored. */
	public void stamp(ResearchEntity entity, String provider, String model, String effort) {
		this.repository.save(entity.withProvenance(provider, model, effort));
	}

	public Optional<ResearchEntity> latest(ResearchKind kind) {
		return this.repository.findFirstByKindAndStatusOrderByProducedAtDesc(kind, ResearchEntity.OK);
	}

	public Optional<ResearchEntity> forDay(ResearchKind kind, LocalDate day) {
		return this.repository.findFirstByKindAndStatusAndDayOrderByProducedAtDesc(kind, ResearchEntity.OK,
				day.toString());
	}

	/** One stored result by its id: how an earlier run of a day is told from the day's last. */
	public Optional<ResearchEntity> byId(ResearchKind kind, String id) {
		return this.repository.findById(id).filter(one -> one.kind() == kind && !one.failed());
	}

	/** Every run of a kind, newest first, failures included. */
	public List<ResearchEntity> history(ResearchKind kind) {
		return this.repository.findByKindOrderByProducedAtDesc(kind);
	}

	public <T> T read(ResearchEntity entity, Class<T> type) {
		return this.json.readValue(entity.findings(), type);
	}

	private LocalDate today() {
		return LocalDate.now(this.clock.withZone(this.zone));
	}
}
