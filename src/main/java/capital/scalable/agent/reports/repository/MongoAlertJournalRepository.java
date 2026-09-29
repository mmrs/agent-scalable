package capital.scalable.agent.reports.repository;

import java.util.List;

import lombok.RequiredArgsConstructor;

import capital.scalable.agent.reports.entity.AlertJournalEntity;

import org.springframework.data.domain.PageRequest;

/** The alert journal, in MongoDB. */
@RequiredArgsConstructor
public class MongoAlertJournalRepository implements AlertJournalRepository {

	private final AlertJournalDocumentRepository documents;

	@Override
	public void append(AlertJournalEntity section) {
		this.documents.save(section);
	}

	@Override
	public List<AlertJournalEntity> recent(int limit) {
		return this.documents.findAllByOrderByAtDesc(PageRequest.of(0, limit));
	}

	@Override
	public List<AlertJournalEntity> forDay(String day) {
		return this.documents.findByDayOrderByAtDesc(day);
	}
}
