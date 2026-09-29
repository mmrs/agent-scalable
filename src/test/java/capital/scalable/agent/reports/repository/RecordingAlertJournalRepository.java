package capital.scalable.agent.reports.repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

/**
 * A journal held in memory, so a test can assert what a cycle recorded.
 *
 * <p>Test scaffolding, not a production mode: the agent requires a database, and the shipped
 * journal is Mongo-backed with nothing behind it.
 */
public class RecordingAlertJournalRepository implements AlertJournalRepository {

	private final List<AlertJournalEntity> sections = new ArrayList<>();

	@Override
	public void append(AlertJournalEntity section) {
		this.sections.add(section);
	}

	/**
	 * Enough for a caller that needs sections back; not the definition of the order.
	 *
	 * <p>What {@code recent} really promises — newest first, limited by a paged query — is the
	 * database's, and is pinned in {@code MongoAlertJournalRepositoryTest}. Assert ordering there,
	 * never against this.
	 */
	@Override
	public List<AlertJournalEntity> recent(int limit) {
		return this.sections.stream()
				.sorted(Comparator.comparing(AlertJournalEntity::at).reversed())
				.limit(limit)
				.toList();
	}

	@Override
	public List<AlertJournalEntity> forDay(String day) {
		return this.sections.stream()
				.filter(section -> section.day().equals(day))
				.sorted(Comparator.comparing(AlertJournalEntity::at).reversed())
				.toList();
	}

	/** Everything recorded, oldest first. */
	public List<AlertJournalEntity> sections() {
		return List.copyOf(this.sections);
	}
}
