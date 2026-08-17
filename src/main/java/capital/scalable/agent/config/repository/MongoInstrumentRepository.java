package capital.scalable.agent.config.repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.config.entity.InstrumentEntity;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Repository;

/**
 * The instrument table in MongoDB, so a mute set on one machine is in force on the other. A
 * fixture run reaches its own database, where migration 002 seeds the same rows: the table is
 * never hand-seeded, so it cannot drift from what the migration says.
 *
 * <p>An adapter: finding, listing, inserting and deleting are Spring Data's. What is written here is
 * only what it has no opinion about.
 *
 * <p>Two properties this shape buys, and the reason it saves an entity rather than composing an update
 * document — an update skips both. A versioned save fails when the row moved underneath the read below,
 * so a lost update becomes a reported one; and the auditing callback fills the timestamps.
 */
@Repository
public class MongoInstrumentRepository implements InstrumentRepository {

	private final InstrumentDocumentRepository documents;

	public MongoInstrumentRepository(InstrumentDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Optional<InstrumentEntity> find(String isin) {
		return this.documents.findById(isin);
	}

	@Override
	public List<InstrumentEntity> all() {
		return this.documents.findAll();
	}

	@Override
	public boolean insertIfAbsent(InstrumentEntity instrument) {
		try {
			this.documents.insert(instrument);
			return true;
		}
		catch (DuplicateKeyException ex) {
			// The expected outcome on all but the first sighting, so it is a return value.
			return false;
		}
	}

	@Override
	public boolean seed(InstrumentEntity shipped) {
		if (insertIfAbsent(shipped)) {
			return true;
		}
		InstrumentEntity current = this.documents.findById(shipped.isin()).orElse(null);
		if (Objects.isNull(current)) {
			// Deleted between the failed insert and this read. Nothing to complete.
			return false;
		}
		InstrumentEntity completed = current.completedBy(shipped);
		if (completed == current) {
			return false;
		}
		this.documents.save(completed);
		return true;
	}

	@Override
	public InstrumentEntity apply(String isin, List<InstrumentEntity.Change> changes,
			Long expectedVersion) {
		InstrumentEntity current = this.documents.findById(isin).orElse(null);

		if (Objects.isNull(current)) {
			if (Objects.nonNull(expectedVersion)) {
				// The caller read a row that is no longer there. Creating a fresh one would report
				// success for a change applied to nothing, which is the case the parameter exists for.
				throw ConcurrentEditException.deleted(isin, expectedVersion);
			}
			// The first change to an instrument creates its row, and the reason travels with it.
			return this.documents.save(
					InstrumentEntity.empty(isin, by(changes), reason(changes)).with(changes));
		}
		if (Objects.nonNull(expectedVersion) && !expectedVersion.equals(current.version())) {
			// Caught here rather than left to the save, so the message can name both versions.
			throw new ConcurrentEditException(isin, expectedVersion, current.version());
		}
		try {
			return this.documents.save(current.with(changes));
		}
		catch (OptimisticLockingFailureException ex) {
			throw new ConcurrentEditException(isin, current.version(), ex);
		}
	}

	@Override
	public void delete(String isin) {
		this.documents.deleteById(isin);
	}

	private static String by(List<InstrumentEntity.Change> changes) {
		return changes.isEmpty() ? "manual" : changes.get(0).by();
	}

	private static String reason(List<InstrumentEntity.Change> changes) {
		return changes.isEmpty() ? null : changes.get(0).reason();
	}
}
