package capital.scalable.agent.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MongoDB is required, and no bean may quietly decide otherwise.
 *
 * <p>Written after the rule failed as prose. Six in-memory repositories were deleted in one pass
 * and two optional-database fallbacks survived it — {@code usageRecorder}, whose tally then meant
 * "since the last restart", and the chat audit's own wiring, written during that same pass.
 *
 * <p>The sweep searched for classes named {@code InMemory*}, and neither wore that name.
 *
 * <p>The shape is what identifies them: a document repository asked for through an
 * {@code ObjectProvider}, so it can be absent. Optional <em>features</em> — logos, desktop delivery,
 * the broker client in a fixture run — stay free to be optional; only persistence does not.
 *
 * <p>Read from source rather than bytecode on purpose: the type argument is what makes an
 * {@code ObjectProvider} an offender, and erasure removes it. An ArchUnit version of this rule
 * passed while the violation it was written for sat in the tree.
 */
class DatabaseIsNeverOptionalTest {

	/**
	 * Whitespace-tolerant across newlines, because the declaration wraps at this project's line
	 * width: a line-by-line version of this scan missed
	 * {@code ObjectProvider<\n\t\tUsageEventDocumentRepository>} entirely.
	 *
	 * <p>{@code Optional} and {@code @Autowired(required = false)} are covered for the same reason
	 * — none is present today, and each says "this store may be absent" just as loudly.
	 */
	private static final Pattern OPTIONAL_PERSISTENCE = Pattern.compile(
			"(ObjectProvider|Optional)\\s*<\\s*[A-Za-z0-9_.]*DocumentRepository\\s*>"
					+ "|@Autowired\\s*\\(\\s*required\\s*=\\s*false\\s*\\)");

	private static List<String> scanProduction() throws IOException {
		List<String> offenders = new ArrayList<>();
		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
				String source = Files.readString(file);
				Matcher found = OPTIONAL_PERSISTENCE.matcher(source);
				while (found.find()) {
					// Line number from the offset, so the failure names somewhere to look.
					long line = source.substring(0, found.start()).lines().count();
					offenders.add(file + ":" + line);
				}
			}
		}
		return offenders;
	}

	@Test
	@DisplayName("no bean takes a document repository as an optional dependency")
	void persistenceIsNeverOptional() throws IOException {
		assertThat(scanProduction())
				.as("a document repository behind an ObjectProvider can be absent, and the branch "
						+ "handling absence is a database-less mode this project no longer has — "
						+ "inject it directly, so a missing collection ends the launch")
				.isEmpty();
	}

	@Test
	@DisplayName("the scan can actually fail")
	void scanIsNotVacuous() throws IOException {
		// The version of this rule that shipped first could not fail, which is worse than no rule:
		// it reads as the strongest kind of check while matching nothing.
		assertThat(OPTIONAL_PERSISTENCE.matcher(
				"UsageRecorderService usageRecorder(ObjectProvider<UsageEventDocumentRepository> documents) {")
				.find()).isTrue();
		assertThat(OPTIONAL_PERSISTENCE.matcher(
				"usageRecorder(ObjectProvider<\n\t\t\tUsageEventDocumentRepository> documents) {")
				.find())
				.as("the declaration wraps at this project's line width")
				.isTrue();
		assertThat(OPTIONAL_PERSISTENCE.matcher("@Autowired(required = false)").find()).isTrue();
		assertThat(OPTIONAL_PERSISTENCE.matcher(
				"ChatPollerService poller(ObjectProvider<ScClient> client) {").find())
				.as("an optional feature is not an optional database")
				.isFalse();

		try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
			assertThat(files.filter(path -> path.toString().endsWith(".java")).count())
					.as("no production sources scanned — did the tree move?")
					.isGreaterThan(50);
		}
	}
}
