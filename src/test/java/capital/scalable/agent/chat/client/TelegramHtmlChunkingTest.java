package capital.scalable.agent.chat.client;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.client.TelegramClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Splitting a long HTML reply into messages Telegram will each accept.
 *
 * <p>The failure this prevents is not cosmetic.
 *
 * <p>Telegram parses every message on its own and rejects one whose markup is unbalanced, so a
 * {@code <b>} cut in half does not arrive looking wrong — the second half of the answer never
 * arrives at all, and the log says the send failed for a reason that reads like a network problem.
 */
class TelegramHtmlChunkingTest {

	private static final Pattern TAG = Pattern.compile("<(/?)([a-z]+)[^>]*>");

	/** Every opening tag in a piece is closed within that same piece. */
	private static void assertBalanced(String piece) {
		Deque<String> open = new ArrayDeque<>();
		Matcher matcher = TAG.matcher(piece);
		while (matcher.find()) {
			if (matcher.group(1).isEmpty()) {
				open.push(matcher.group(2));
			}
			else {
				assertThat(open.poll()).as("closing </%s> in: %s", matcher.group(2), piece)
						.isEqualTo(matcher.group(2));
			}
		}
		assertThat(open).as("tags left open at the end of: %s", piece).isEmpty();
	}

	@Test
	@DisplayName("short HTML is one message, untouched")
	void shortTextIsOnePiece() {
		assertThat(TelegramClient.chunkHtml("<b>hello</b>", 4096))
				.containsExactly("<b>hello</b>");
	}

	@Test
	@DisplayName("a span crossing the boundary is closed and reopened")
	void spanIsClosedAndReopened() {
		String text = "<b>" + "word ".repeat(100) + "</b>";

		List<String> pieces = TelegramClient.chunkHtml(text, 200);

		assertThat(pieces).hasSizeGreaterThan(1);
		pieces.forEach(TelegramHtmlChunkingTest::assertBalanced);
		assertThat(pieces.get(1)).as("the emphasis resumes rather than vanishing").startsWith("<b>");
	}

	@Test
	@DisplayName("a link is reopened with its href, not as a bare anchor")
	void linkKeepsItsHref() {
		String text = "<a href=\"https://example.com/x\">" + "word ".repeat(100) + "</a>";

		List<String> pieces = TelegramClient.chunkHtml(text, 200);

		assertThat(pieces).hasSizeGreaterThan(1);
		// Telegram rejects <a> with no href; reopening the name alone would lose the whole part.
		assertThat(pieces.get(1)).startsWith("<a href=\"https://example.com/x\">");
	}

	@Test
	@DisplayName("no piece is ever cut inside a tag")
	void neverCutsInsideATag() {
		String text = ("<b>bold</b> <i>italic</i> <a href=\"https://example.com/aaaaaaaaaa\">link"
				+ "</a> ").repeat(40);

		for (String piece : TelegramClient.chunkHtml(text, 220)) {
			assertThat(piece.chars().filter(c -> c == '<').count())
					.as("an unmatched '<' means a tag was split: %s", piece)
					.isEqualTo(piece.chars().filter(c -> c == '>').count());
		}
	}

	@Test
	@DisplayName("no piece is cut inside an entity")
	void neverCutsInsideAnEntity() {
		String text = ("AT&amp;T and 5 &lt; 7 and 9 &gt; 3. ").repeat(60);

		for (String piece : TelegramClient.chunkHtml(text, 150)) {
			assertThat(piece).as("a half-written entity: %s", piece)
					.doesNotMatch("(?s).*&[#a-zA-Z0-9]*$");
		}
	}

	@Test
	@DisplayName("every piece fits, so none is rejected for length")
	void everyPieceFits() {
		String text = ("<b>" + "x".repeat(50) + "</b>\n").repeat(60);

		for (String piece : TelegramClient.chunkHtml(text, 300)) {
			assertThat(piece.length()).isLessThanOrEqualTo(300);
		}
	}

	@Test
	@DisplayName("one unsplittable wall is sent whole rather than not at all")
	void unsplittableTextIsStillSent() {
		// Nothing to cut on. Sending it and letting Telegram decide beats dropping it silently.
		String wall = "y".repeat(500);

		assertThat(TelegramClient.chunkHtml(wall, 100))
				.as("the text must survive somewhere")
				.satisfies(pieces -> assertThat(String.join("", pieces)).contains(wall));
	}
}
