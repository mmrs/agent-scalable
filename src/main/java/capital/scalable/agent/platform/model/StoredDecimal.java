package capital.scalable.agent.platform.model;

import java.math.BigDecimal;
import java.util.Objects;

import org.bson.types.Decimal128;

/** A figure on its way into MongoDB and back; one that is missing stays missing. */
public final class StoredDecimal {

	private StoredDecimal() {
	}

	public static Decimal128 of(BigDecimal value) {
		return Objects.isNull(value) ? null : new Decimal128(value);
	}

	public static BigDecimal read(Decimal128 value) {
		return Objects.isNull(value) ? null : value.bigDecimalValue();
	}
}
