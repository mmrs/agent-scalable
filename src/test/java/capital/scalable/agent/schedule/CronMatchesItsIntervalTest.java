package capital.scalable.agent.schedule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.Yaml;

import org.springframework.boot.convert.DurationStyle;
import org.springframework.scheduling.support.CronExpression;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Each firing schedule fires as often as the duration beside it says.
 *
 * <p>The two are separate settings that must agree, and the configuration says so four times in
 * prose — "change together with `tick` above, which validation still reads".
 *
 * <p>Prose is not a constraint. Changing one and not the other leaves code reasoning about a
 * cadence the scheduler does not run at, and every symptom is a timing oddity, not an error.
 *
 * <p>Discovered from the file rather than listed here, so a fifth pair added later is checked
 * without anyone remembering to add it.
 */
class CronMatchesItsIntervalTest {

	private static final Path CONFIG = Path.of("src/main/resources/settings-seed.yaml");

	/** One firing schedule and the duration declared beside it. */
	private record Pair(String path, String cron, Duration declared) {
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> configuration() {
		try {
			return new Yaml().load(Files.readString(CONFIG));
		}
		catch (IOException ex) {
			throw new IllegalStateException("could not read " + CONFIG, ex);
		}
	}

	/**
	 * Every key holding a cron expression, paired with its sibling duration.
	 *
	 * <p>The sibling is the same name with "cron" swapped for "interval", or a plain {@code tick}
	 * or {@code interval} in the same block — the three shapes the file actually uses.
	 */
	private static List<Pair> pairs() {
		List<Pair> found = new ArrayList<>();
		collect("", configuration(), found);
		return found;
	}

	@SuppressWarnings("unchecked")
	private static void collect(String prefix, Map<String, Object> node, List<Pair> found) {
		for (Map.Entry<String, Object> entry : new LinkedHashMap<>(node).entrySet()) {
			Object value = entry.getValue();
			if (value instanceof Map<?, ?> child) {
				collect(prefix + entry.getKey() + ".", (Map<String, Object>) child, found);
				continue;
			}
			if (!entry.getKey().endsWith("cron") || !(value instanceof String cron)) {
				continue;
			}
			Object beside = node.get(entry.getKey().replace("cron", "interval"));
			if (Objects.isNull(beside)) {
				beside = node.get("tick");
			}
			if (Objects.isNull(beside)) {
				beside = node.get("interval");
			}
			if (beside instanceof String duration) {
				found.add(new Pair(prefix + entry.getKey(), cron,
						DurationStyle.detectAndParse(duration)));
			}
		}
	}

	/** The gaps between successive firings over a day, from a fixed instant. */
	private static List<Duration> gaps(String cron) {
		CronExpression expression = CronExpression.parse(cron);
		List<Duration> gaps = new ArrayList<>();
		LocalDateTime at = LocalDateTime.parse("2026-08-24T00:00:00");
		LocalDateTime end = at.plusDays(1);
		LocalDateTime previous = expression.next(at);
		while (Objects.nonNull(previous) && previous.isBefore(end)) {
			LocalDateTime next = expression.next(previous);
			if (Objects.isNull(next) || !next.isBefore(end)) {
				break;
			}
			gaps.add(Duration.between(previous, next));
			previous = next;
		}
		return gaps;
	}

	@Test
	@DisplayName("every cron fires exactly as often as the duration beside it declares")
	void cronMatchesTheDeclaredInterval() {
		List<Pair> pairs = pairs();
		assertThat(pairs)
				.as("the scan must find the pairs, or this test proves nothing")
				.hasSizeGreaterThanOrEqualTo(4);

		assertThat(pairs).allSatisfy(pair -> {
			List<Duration> gaps = gaps(pair.cron());
			assertThat(gaps).as("%s: '%s' fires less than twice a day, so the pairing cannot be "
					+ "checked this way", pair.path(), pair.cron()).isNotEmpty();
			assertThat(gaps).as("%s declares %s but '%s' fires at %s",
							pair.path(), pair.declared(), pair.cron(), gaps.getFirst())
					.containsOnly(pair.declared());
		});
	}
}
