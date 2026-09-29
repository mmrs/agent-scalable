package capital.scalable.agent.reports.repository;

import java.util.List;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;

/**
 * The {@code alert_journal} collection, as Spring Data exposes it.
 *
 * <p>Reached through {@link AlertJournalRepository} rather than injected directly, so the writer
 * and the index page depend on the narrow port instead of on Spring Data's twenty methods.
 */
public interface AlertJournalDocumentRepository extends MongoRepository<AlertJournalEntity, String> {

	/**
	 * Paged, not filtered in memory.
	 *
	 * <p>The collection carries no TTL, so it only grows — reading all of it to show thirty
	 * sections would get slower every day the agent runs.
	 */
	List<AlertJournalEntity> findAllByOrderByAtDesc(Pageable pageable);

	/** A day's sections. Unpaged on purpose: a day holds as many as the monitor spoke that day. */
	List<AlertJournalEntity> findByDayOrderByAtDesc(String day);
}
