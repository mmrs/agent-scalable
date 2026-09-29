package capital.scalable.agent.reports.repository;

import java.util.List;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

/**
 * Where the record of what the agent announced is kept.
 *
 * <p>Append-only: a cycle's entries are written once and never revised, for the same reason the
 * chat transcript is — a journal that can be edited is not one.
 */
public interface AlertJournalRepository {

	void append(AlertJournalEntity section);

	/** Most recent first, for the index page. */
	List<AlertJournalEntity> recent(int limit);

	/** One civil day's sections, newest first, as {@code yyyy-MM-dd} — what a day's report holds. */
	List<AlertJournalEntity> forDay(String day);
}
