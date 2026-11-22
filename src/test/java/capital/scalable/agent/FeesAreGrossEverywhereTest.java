package capital.scalable.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One fact, one answer: {@code amount} is gross of fees, everywhere it is described
 * (docs/conventions.md §10).
 *
 * <p>The claim is load-bearing — it decides whether a realized figure is the money made or a price
 * difference — and it is stated in four kinds of place: the record's Javadoc, the ledger, the MCP
 * tool text the user reads, and a test name.
 *
 * <p>Correcting one copy and not the others leaves the rest asserting the opposite, which is how
 * the disproven claim reaches a user as fact. This fails the build on the second copy instead.
 */
class FeesAreGrossEverywhereTest {

	/** The disproven claim, in the tenses that assert it rather than recount it. */
	private static final Pattern FEES_ARE_INSIDE = Pattern.compile(
			"(?i)fees?\\s+(are|is)\\s+(already\\s+)?(inside|included|within|part\\s+of)"
					+ "|(?i)\\bnet\\s+of\\s+(order\\s+)?fees");

	/** The claim as it should read, used to prove the scan reaches real text. */
	private static final Pattern FEES_ARE_GROSS =
			Pattern.compile("(?i)gross\\s+of\\s+(order\\s+)?fees");

	private static final List<Path> SCANNED = List.of(
			Path.of("src/main/java"), Path.of("src/test/java"),
			Path.of("src/main/resources"), Path.of("docs"));

	/**
	 * Two files quote the wrong claim rather than assert it: conventions §10 explains the incident,
	 * and this test carries the wording as a fixture. Exempted by name so the exemption is visible
	 * rather than a hole in the regex.
	 */
	private static final List<String> QUOTES_RATHER_THAN_CLAIMS =
			List.of("conventions.md", "FeesAreGrossEverywhereTest.java");

	record Claim(String file, int line, String text) {
	}

	private static List<Claim> scanFor(Pattern pattern) throws IOException {
		List<Claim> found = new ArrayList<>();
		for (Path root : SCANNED) {
			try (Stream<Path> files = Files.walk(root)) {
				// An image holds no prose, and does not decode as text.
				for (Path file : files.filter(Files::isRegularFile)
						.filter(file -> !file.toString().endsWith(".png")).toList()) {
					if (QUOTES_RATHER_THAN_CLAIMS.stream().anyMatch(file.toString()::endsWith)) {
						continue;
					}
					List<String> lines = Files.readAllLines(file);
					for (int i = 0; i < lines.size(); i++) {
						if (pattern.matcher(lines.get(i)).find()) {
							found.add(new Claim(file.toString(), i + 1, lines.get(i).strip()));
						}
					}
				}
			}
		}
		return found;
	}

	@Test
	@DisplayName("nothing claims fees are inside the trade amount")
	void feesAreNeverClaimedInside() throws IOException {
		// The guard must be able to fail: if the scan reached nothing, the absence proves nothing.
		assertThat(scanFor(FEES_ARE_GROSS))
				.as("no source states the correct claim — the scan is broken, not clean")
				.isNotEmpty();

		assertThat(scanFor(FEES_ARE_INSIDE))
				.as("§10: `amount` is quantity times price, with fees arriving as separate cash "
						+ "rows. A source saying otherwise contradicts RealizedLedgerService and reaches "
						+ "the user as fact.")
				.isEmpty();
	}

	@Test
	@DisplayName("the pattern matches the claim that actually shipped")
	void patternCatchesTheRealWording() {
		assertThat(FEES_ARE_INSIDE.matcher(
				"Fees are already inside {@code amount} on both sides, which is what makes the")
				.find()).isTrue();
		assertThat(FEES_ARE_INSIDE.matcher("figures are net of order fees and of tax").find())
				.isTrue();
		assertThat(FEES_ARE_INSIDE.matcher("Figures are gross of order fees and of tax").find())
				.isFalse();
	}
}
