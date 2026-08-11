package capital.scalable.agent.chat.client;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.client.TelegramClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Telegram rejects an over-length message outright. Unsplit, a long answer does not arrive
 * truncated — it does not arrive at all, and the failure reads as a network problem.
 */
class TelegramChunkingTest {

	@Test
	@DisplayName("a short message is one piece, unchanged")
	void shortIsUnchanged() {
		assertThat(TelegramClient.chunk("hello", 4096)).containsExactly("hello");
	}

	@Test
	@DisplayName("no piece exceeds the limit")
	void piecesRespectTheLimit() {
		String long_ = ("line of text\n").repeat(1000);

		assertThat(TelegramClient.chunk(long_, 4096))
				.isNotEmpty()
				.allSatisfy(piece -> assertThat(piece.length()).isLessThanOrEqualTo(4096));
	}

	@Test
	@DisplayName("splitting prefers a line break, so a row is not cut in half")
	void splitsOnLineBreaks() {
		String text = ("0123456789\n").repeat(60);   // 660 chars

		List<String> pieces = TelegramClient.chunk(text, 100);

		assertThat(pieces).allSatisfy(piece ->
				assertThat(piece).doesNotMatch("(?s).*\\d{11,}.*"));
	}

	@Test
	@DisplayName("nothing is lost across the split")
	void nothingIsLost() {
		String text = ("alpha beta gamma\n").repeat(500);

		String rejoined = String.join("\n", TelegramClient.chunk(text, 1000));

		assertThat(rejoined.replaceAll("\\s+", ""))
				.isEqualTo(text.replaceAll("\\s+", ""));
	}

	@Test
	@DisplayName("one enormous line is split rather than failing to send")
	void unbrokenLineIsStillSplit() {
		// A hard split is the fallback, not the rule — but refusing to send is worse.
		String wall = "x".repeat(10_000);

		assertThat(TelegramClient.chunk(wall, 4096))
				.hasSize(3)
				.allSatisfy(piece -> assertThat(piece.length()).isLessThanOrEqualTo(4096));
	}

	@Test
	@DisplayName("exactly at the limit is a single message")
	void exactlyAtLimit() {
		assertThat(TelegramClient.chunk("y".repeat(4096), 4096)).hasSize(1);
	}

	@Test
	@DisplayName("null and empty are handled without a special case at the call site")
	void nullIsSafe() {
		assertThat(TelegramClient.chunk(null, 4096)).containsExactly("");
		assertThat(TelegramClient.chunk("", 4096)).containsExactly("");
	}
}
