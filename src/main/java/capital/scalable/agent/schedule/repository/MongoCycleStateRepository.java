package capital.scalable.agent.schedule.repository;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.schedule.entity.CycleStateEntity;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

/**
 * When the monitor last completed a cycle, in MongoDB.
 *
 * <p>An adapter over {@link CycleStateDocumentRepository}. The increment stays a server-side
 * {@code $inc} rather than a saved entity because atomicity is the requirement; the insert below runs
 * only for the first cycle ever, and losing its race means the record exists and the update applies.
 */
@Repository
public class MongoCycleStateRepository implements CycleStateRepository {

	private final CycleStateDocumentRepository documents;

	public MongoCycleStateRepository(CycleStateDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<Instant> lastCompleted() {
		return this.documents.findById(CycleStateEntity.CURRENT)
				.map(CycleStateEntity::lastCompleted);
	}

	@Override
	public long count() {
		return this.documents.findById(CycleStateEntity.CURRENT)
				.map(stored -> Objects.isNull(stored.count()) ? 0L : stored.count())
				.orElse(0L);
	}

	@Override
	public void recordCompleted(Instant when) {
		if (this.documents.applyCompleted(CycleStateEntity.CURRENT, when) > 0) {
			return;
		}
		try {
			this.documents.insert(CycleStateEntity.first(when));
		}
		catch (DuplicateKeyException ex) {
			// Another process created the record between the update and this insert.
			this.documents.applyCompleted(CycleStateEntity.CURRENT, when);
		}
	}

	@Override
	public Optional<Instant> lastPnlNotice() {
		return this.documents.findById(CycleStateEntity.PNL_NOTICE).map(CycleStateEntity::lastCompleted);
	}

	@Override
	public void recordPnlNotice(Instant when) {
		this.documents.save(new CycleStateEntity(CycleStateEntity.PNL_NOTICE, when, null));
	}
}
