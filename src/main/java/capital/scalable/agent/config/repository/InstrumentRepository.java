package capital.scalable.agent.config.repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

import capital.scalable.agent.config.entity.InstrumentEntity;

/**
 * Reading and changing the instrument table.
 *
 * <p>A port rather than {@link InstrumentDocumentRepository} itself, for two reasons: the agent
 * supports running with no database at all, as every other store here does, and {@code MongoRepository}
 * is a twenty-method interface that no hand-written test double can reasonably implement — the failure
 * cases worth pinning are an unreadable store and a stale version.
 *
 * <p>There is no {@code save} taking a whole document: a caller that could replace a row could replace
 * its history with it, and the point of keeping the history beside the values is that they are written
 * together or not at all. Seeding and discovery insert; everything else goes through {@link #apply}.
 */
public interface InstrumentRepository {

	Optional<InstrumentEntity> find(String isin);

	List<InstrumentEntity> all();

	/**
	 * Insert a row for an instrument that has none, and do nothing if one exists.
	 *
	 * <p>The "do nothing" half is the safety property: discovery runs on every snapshot, and an upsert
	 * would overwrite a symbol somebody set with the null it just failed to find, once a minute.
	 *
	 * @return true when a row was created
	 */
	boolean insertIfAbsent(InstrumentEntity instrument);

	/**
	 * Insert the shipped row, or fill in what an existing row does not know.
	 *
	 * <p>Fills nulls only, never overwriting a value somebody set. Without this, a row discovery
	 * inserted before the seeding migration ran would keep its blank name and symbol forever: the
	 * insert is refused, the migration records itself as executed, and nothing retries.
	 *
	 * @return true when anything was written
	 */
	boolean seed(InstrumentEntity shipped);

	/**
	 * Apply changes to one instrument, recording them in the same write.
	 *
	 * @param expectedVersion the version the caller read, or null to accept the current one
	 */
	InstrumentEntity apply(String isin, List<InstrumentEntity.Change> changes, Long expectedVersion);

	void delete(String isin);

	/** Raised rather than resolved: one of two intentions has to lose, and picking silently is how a
	 * mute comes back on its own. */
	class ConcurrentEditException extends RuntimeException {

		public ConcurrentEditException(String isin, Long expected, Long actual) {
			super("%s was changed elsewhere: expected version %s, found %s".formatted(isin, expected,
					Objects.isNull(actual) ? "no row" : actual));
		}

		public ConcurrentEditException(String isin, Long expected, Throwable cause) {
			super("%s was changed elsewhere: expected version %s".formatted(isin, expected), cause);
		}

		/** The row the caller read has been deleted — named, because {@code null} fits both above. */
		public static ConcurrentEditException deleted(String isin, Long expected) {
			return new ConcurrentEditException(isin, expected, (Long) null);
		}
	}
}
