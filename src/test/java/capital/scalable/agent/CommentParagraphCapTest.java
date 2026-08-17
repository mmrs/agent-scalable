package capital.scalable.agent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.util.StringUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Conventions §6: three lines is the cap on a comment paragraph.
 *
 * <p>The one convention in the file nothing pinned — which is how 135 over-cap paragraphs
 * accumulated before the cleanup of 13.08.2026. A blank comment line starts a new paragraph, so
 * the cap bounds paragraphs, never comments; splitting is always available.
 */
class CommentParagraphCapTest {

	private static final int CAP = 3;

	/** Lists and code samples are not prose; §6 caps paragraphs, and these are neither. */
	private static final String[] BLOCK_TAGS =
			{ "<ul>", "<ol>", "<pre>", "<li>", "<table>", "<blockquote>" };

	/** One paragraph that exceeded the cap: where it starts, and how long it ran. */
	record Offence(String file, int line, int length, String opening) {
	}

	/**
	 * Every over-cap comment paragraph in the given lines.
	 *
	 * <p>A {@code @param}-style tag starts its own paragraph: tags are entries, not prose, so four
	 * one-line tags are four paragraphs — while one tag running past the cap is still an offence.
	 */
	static List<Offence> scan(String file, List<String> lines) {
		List<Offence> offences = new ArrayList<>();
		List<String> paragraph = new ArrayList<>();
		int start = 0;
		for (int i = 0; i < lines.size(); i++) {
			String stripped = lines.get(i).strip();
			String body = null;
			if (stripped.startsWith("*") && !stripped.startsWith("*/")) {
				body = stripped.substring(1).strip();
			}
			else if (stripped.startsWith("//")) {
				body = stripped.substring(2).strip();
			}
			if (!StringUtils.hasLength(body) || body.startsWith("@")) {
				flush(offences, file, start, paragraph);
				paragraph.clear();
			}
			if (StringUtils.hasLength(body)) {
				if (paragraph.isEmpty()) {
					start = i + 1;
				}
				paragraph.add(body);
			}
		}
		flush(offences, file, start, paragraph);
		return offences;
	}

	private static void flush(List<Offence> offences, String file, int start, List<String> lines) {
		if (lines.size() <= CAP) {
			return;
		}
		String opening = lines.get(0).toLowerCase(Locale.ROOT);
		for (String tag : BLOCK_TAGS) {
			if (opening.startsWith(tag) || opening.startsWith("<p>" + tag)) {
				return;
			}
		}
		offences.add(new Offence(file, start, lines.size(), lines.get(0)));
	}

	private static int scanTree(String root, List<Offence> offences) throws IOException {
		int scanned = 0;
		try (Stream<Path> files = Files.walk(Path.of(root))) {
			for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
				offences.addAll(scan(file.toString(), Files.readAllLines(file)));
				scanned++;
			}
		}
		return scanned;
	}

	@Test
	@DisplayName("no production comment paragraph exceeds three lines")
	void productionParagraphsAreCapped() throws IOException {
		List<Offence> offences = new ArrayList<>();
		int scanned = scanTree("src/main/java", offences);

		assertThat(scanned).as("no production sources scanned — did the tree move?")
				.isGreaterThan(100);
		assertThat(offences)
				.as("§6: a paragraph over three lines is split or shortened, never left. A class "
						+ "with two reasons gets two paragraphs — a blank comment line is the split.")
				.isEmpty();
	}

	/**
	 * §6 is a rule about comments, not about production comments.
	 *
	 * <p>This tree went unscanned until 17.08.2026 and had accumulated 112 over-cap paragraphs
	 * while main had none — the cap held exactly where it was enforced and nowhere else.
	 */
	@Test
	@DisplayName("no test comment paragraph exceeds three lines either")
	void testParagraphsAreCapped() throws IOException {
		List<Offence> offences = new ArrayList<>();
		int scanned = scanTree("src/test/java", offences);

		assertThat(scanned).as("no test sources scanned — did the tree move?")
				.isGreaterThan(100);
		assertThat(offences)
				.as("§6 applies here too: split the paragraph or shorten it, never leave it.")
				.isEmpty();
	}

	@Test
	@DisplayName("the scanner flags an over-cap paragraph — the assertion above can fail")
	void scannerCanFail() {
		List<Offence> offences = scan("synthetic", List.of(
				"\t/**",
				"\t * One line of prose that keeps going and going,",
				"\t * a second line of the same paragraph,",
				"\t * a third line still in it,",
				"\t * and a fourth line past the cap.",
				"\t */"));

		assertThat(offences).singleElement().satisfies(offence -> {
			assertThat(offence.length()).isEqualTo(4);
			assertThat(offence.line()).isEqualTo(2);
		});
	}

	@Test
	@DisplayName("a blank comment line splits paragraphs, so long comments stay legal")
	void blankLineSplits() {
		assertThat(scan("synthetic", List.of(
				"\t// three lines of one thought,",
				"\t// second line,",
				"\t// third line.",
				"\t//",
				"\t// and a second thought, separately."))).isEmpty();
	}

	@Test
	@DisplayName("lists and code samples are not paragraphs")
	void blockTagsAreExempt() {
		assertThat(scan("synthetic", List.of(
				"\t * <ul>",
				"\t * <li>one",
				"\t * <li>two",
				"\t * <li>three",
				"\t * <li>four"))).isEmpty();
	}

	@Test
	@DisplayName("javadoc tags are entries, not prose — but one tag can still run too long")
	void tagsStartTheirOwnParagraphs() {
		assertThat(scan("synthetic", List.of(
				"\t * @param a one line",
				"\t * @param b one line",
				"\t * @param c one line",
				"\t * @param d one line"))).isEmpty();

		assertThat(scan("synthetic", List.of(
				"\t * @param a a tag whose explanation",
				"\t * runs to a second line,",
				"\t * a third line,",
				"\t * and a fourth."))).singleElement();
	}
}
