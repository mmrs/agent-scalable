package capital.scalable.agent.schedule.entity;

import java.util.List;

import org.bson.types.Decimal128;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * Alert memory, one document, replaced wholesale on every save — the readings are a set, not a
 * log, and a key dropped from the state must not survive in the store.
 *
 * <p>{@code value} is {@link Decimal128} in the entity, not {@code BigDecimal}, on purpose: it is the
 * wire type, so a wrong-typed value in the store fails the load instead of being quietly converted.
 * The adapter owns the translation to the domain's {@code BigDecimal}.
 *
 * <p>No TTL, and none may be added: the re-alert gates measure movement from the last alert
 * fired, so expiring this collection re-fires alerts the user has already seen (design D10).
 */
@Document(AlertStateEntity.COLLECTION)
public record AlertStateEntity(

		@Id String id,

		List<Reading> readings) {

	public static final String COLLECTION = "alert_state";

	public static final String CURRENT = "current";

	/**
	 * The stored field says {@code action} where the model says kind; renaming a live field buys
	 * nothing. The four run fields are nullable — all null means no streak, which is also what
	 * documents written before runs existed mean, so absence needs no migration.
	 */
	public record Reading(String isin, String action, Decimal128 value,
			String runDirection, Integer runLength, Decimal128 runOrigin, Decimal128 runExtreme) {

		/** A reading with no run — the shape every pre-ladder document loads as. */
		public Reading(String isin, String action, Decimal128 value) {
			this(isin, action, value, null, null, null, null);
		}
	}

	public static AlertStateEntity current(List<Reading> readings) {
		return new AlertStateEntity(CURRENT, readings);
	}
}
