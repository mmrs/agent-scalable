package capital.scalable.agent.broker.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Which recorded envelope answers a given call.
 *
 * <p>Most specific first: a per-instrument fixture overrides the generic one for the same command,
 * so a test can pin one instrument's response without having to record every other. Flags are
 * sorted so the same call always resolves to the same name whatever order they were supplied in.
 *
 * <p>Matches the naming the Python fixtures already use, because both implementations read the
 * same directory during the migration and a divergence here would silently feed them different
 * data — which the parity oracle would then report as an engine disagreement.
 */
final class FixtureNames {

	private FixtureNames() {
	}

	static List<String> candidatesFor(String command, Map<String, Object> flags) {
		String base = command.strip().replace(' ', '-');

		StringBuilder specific = new StringBuilder(base);
		// Booleans and nulls are excluded: they name no value, so including them would invent a
		// filename no fixture was ever recorded under.
		for (Map.Entry<String, Object> flag : new TreeMap<>(flags).entrySet()) {
			Object value = flag.getValue();
			if (Objects.isNull(value) || value instanceof Boolean) {
				continue;
			}
			specific.append('-').append(flag.getKey().replace('_', '-')).append('-').append(value);
		}

		List<String> candidates = new ArrayList<>();
		if (!specific.toString().equals(base)) {
			candidates.add(specific + ".json");
		}
		candidates.add(base + ".json");
		return List.copyOf(candidates);
	}
}
