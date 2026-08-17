package capital.scalable.agent.schedule.repository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.bson.types.Decimal128;

import capital.scalable.agent.engine.model.AlertKey;
import capital.scalable.agent.engine.model.AlertState;
import capital.scalable.agent.schedule.entity.AlertStateEntity;

import org.springframework.stereotype.Repository;
import org.springframework.util.CollectionUtils;

/**
 * Alert memory in MongoDB.
 *
 * <p>An adapter over {@link AlertStateDocumentRepository}: {@code save} replaces the one document
 * wholesale, which is the set-not-log semantics this state needs, and the entity's {@link Decimal128}
 * field keeps the load strict — a wrong-typed value fails it, and the journal refuses the cycle.
 */
@Repository
public class MongoAlertStateRepository implements AlertStateRepository {

	private final AlertStateDocumentRepository documents;

	public MongoAlertStateRepository(AlertStateDocumentRepository documents) {
		this.documents = documents;
	}

	@Override
	public AlertState load() {
		AlertStateEntity stored = this.documents.findById(AlertStateEntity.CURRENT).orElse(null);
		if (Objects.isNull(stored)) {
			return AlertState.empty();
		}
		// Written-and-empty is not never-written: the first is a portfolio with nothing to
		// remember, the second would re-seed everything.
		Map<AlertKey, BigDecimal> restored = new LinkedHashMap<>();
		for (AlertStateEntity.Reading reading : CollectionUtils.isEmpty(stored.readings())
				? List.<AlertStateEntity.Reading>of() : stored.readings()) {
			restored.put(new AlertKey(reading.isin(), AlertKey.Kind.valueOf(reading.action())),
					reading.value().bigDecimalValue());
		}
		return AlertState.of(restored);
	}

	@Override
	public void save(AlertState state) {
		List<AlertStateEntity.Reading> readings = new ArrayList<>();
		state.readings().forEach((key, value) -> readings.add(new AlertStateEntity.Reading(
				key.isin(), key.kind().name(), new Decimal128(round(value)))));
		this.documents.save(AlertStateEntity.current(readings));
	}

	/**
	 * Six decimal places: readable in the shell instead of a 34-digit expansion, yet five orders
	 * of magnitude below the smallest re-alert gate — the arithmetic never notices.
	 */
	private static BigDecimal round(BigDecimal value) {
		return value.scale() > 6 ? value.setScale(6, RoundingMode.HALF_EVEN) : value;
	}
}
