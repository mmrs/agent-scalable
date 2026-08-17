package capital.scalable.agent.schedule.repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import capital.scalable.agent.engine.service.ExtremeTrackerService;
import capital.scalable.agent.schedule.entity.ExtremeStateEntity;

import org.springframework.stereotype.Repository;

/**
 * Extremes in MongoDB, one document per instrument.
 *
 * <p>An adapter over {@link ExtremeStateDocumentRepository}. Forgetting is part of saving: an
 * instrument absent from the map is deleted, because one left behind would resurrect on the next load
 * with an extreme nothing maintains — including when the map is empty and the sweep clears all.
 */
@Repository
public class MongoExtremeStateRepository implements ExtremeStateRepository {

	private final ExtremeStateDocumentRepository documents;

	public MongoExtremeStateRepository(ExtremeStateDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public Map<String, ExtremeTrackerService.Extreme> load() {
		Map<String, ExtremeTrackerService.Extreme> out = new HashMap<>();
		for (ExtremeStateEntity stored : this.documents.findAll()) {
			out.put(stored.isin(), stored.toExtreme());
		}
		return out;
	}

	@Override
	public void save(Map<String, ExtremeTrackerService.Extreme> extremes) {
		List<ExtremeStateEntity> entities = extremes.entrySet().stream()
				.map(entry -> ExtremeStateEntity.of(entry.getKey(), entry.getValue()))
				.toList();
		this.documents.saveAll(entities);
		this.documents.deleteByIsinNotIn(extremes.keySet());
	}
}
