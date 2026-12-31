package capital.scalable.agent.broker.client;

import java.math.BigDecimal;
import java.util.Objects;

import tools.jackson.databind.JsonNode;

/**
 * Reads one value out of a broker answer, the same way for every reader.
 *
 * <p>The broker writes a number as a JSON number or as a string, and names a field differently
 * between answers, so a caller gives every path it knows. What is not there is null, never zero.
 */
public final class BrokerJson {

	private BrokerJson() {
	}

	/** The first of these dotted paths that holds a value, or null. */
	public static JsonNode first(JsonNode record, String... paths) {
		for (String path : paths) {
			JsonNode node = record;
			for (String segment : path.split("\\.")) {
				node = Objects.isNull(node) ? null : node.get(segment);
			}
			if (Objects.nonNull(node) && !node.isNull()) {
				return node;
			}
		}
		return null;
	}

	public static BigDecimal decimal(JsonNode record, String... paths) {
		String value = text(record, paths);
		try {
			return Objects.isNull(value) ? null : new BigDecimal(value);
		}
		catch (NumberFormatException ex) {
			return null;
		}
	}

	public static String text(JsonNode record, String... paths) {
		JsonNode node = first(record, paths);
		return Objects.isNull(node) || node.isObject() || node.isArray() ? null : node.asString();
	}

	public static String textOr(JsonNode record, String[] paths, String fallback) {
		return Objects.requireNonNullElse(text(record, paths), fallback);
	}

	public static boolean isTrue(JsonNode record, String... paths) {
		JsonNode node = first(record, paths);
		return Objects.nonNull(node) && node.isBoolean() && node.asBoolean();
	}
}
