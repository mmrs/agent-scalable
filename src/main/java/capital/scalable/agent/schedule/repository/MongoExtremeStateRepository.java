package capital.scalable.agent.schedule.repository;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
	public void save(Map<String, ExtremeTrackerService.Extreme> previous,
			Map<String, ExtremeTrackerService.Extreme> next) {
		// Only what moved. A record is rare by nature, so on almost every cycle this writes
		// nothing at all — where it used to write one document per tracked instrument, once a
		// minute, and time out waiting for a shared cluster to replicate them.
		List<ExtremeStateEntity> changed = next.entrySet().stream()
				.filter(entry -> !Objects.equals(previous.get(entry.getKey()), entry.getValue()))
				.map(entry -> ExtremeStateEntity.of(entry.getKey(), entry.getValue()))
				.toList();
		if (!changed.isEmpty()) {
			this.documents.saveAll(changed);
		}
		// Forgetting is part of saving, but only when something has actually left: the delete
		// matched nothing on every quiet cycle and still cost a round trip.
		if (!previous.keySet().equals(next.keySet())) {
			this.documents.deleteByIsinNotIn(next.keySet());
		}
	}
}
