package capital.scalable.agent.chat.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A bot token is a URL. This check is what stands between a leaked one and someone reading a real
 * brokerage account, so every case here is an unauthorised party getting an answer.
 */
class ChatAuthorisationServiceTest {

	private static final String MINE = "123456789";

	private final ChatAuthorisationService auth = new ChatAuthorisationService(MINE);

	@Test
	@DisplayName("the configured chat is authorised")
	void configuredChatPasses() {
		assertThat(this.auth.decide(MINE).authorised()).isTrue();
	}

	@ParameterizedTest
	@ValueSource(strings = { "999", "12345678", "1234567890", " 123456789x", "-123456789" })
	@DisplayName("any other chat is refused")
	void otherChatsRefused(String chatId) {
		assertThat(this.auth.decide(chatId).authorised()).isFalse();
	}

	@Test
	@DisplayName("matching is exact — a prefix of the real id is not enough")
	void prefixIsNotEnough() {
		// A prefix or contains check here would let a neighbouring chat id through.
		assertThat(this.auth.decide("1234").authorised()).isFalse();
		assertThat(this.auth.decide(MINE + "0").authorised()).isFalse();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("a message with no chat id is refused")
	void missingChatRefused(String chatId) {
		assertThat(this.auth.decide(chatId).authorised()).isFalse();
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("an unconfigured bot answers nobody, rather than everybody")
	void unconfiguredAnswersNobody(String configured) {
		ChatAuthorisationService unconfigured = new ChatAuthorisationService(configured);

		assertThat(unconfigured.isConfigured()).isFalse();
		assertThat(unconfigured.decide(MINE).authorised()).isFalse();
		assertThat(unconfigured.decide("anything").authorised()).isFalse();
	}

	@Test
	@DisplayName("surrounding whitespace does not change the decision either way")
	void whitespaceNormalised() {
		assertThat(new ChatAuthorisationService("  " + MINE + "  ").decide(MINE).authorised()).isTrue();
		assertThat(this.auth.decide("  " + MINE + "  ").authorised()).isTrue();
	}

	@Test
	@DisplayName("a refusal carries the chat id and a reason, so the attempt is evidence")
	void refusalIsRecordable() {
		// An unauthorised message is the first sign a token has escaped; discarding it quietly
		// destroys that evidence.
		ChatAuthorisationService.Decision decision = this.auth.decide("999");

		assertThat(decision.chatId()).isEqualTo("999");
		assertThat(decision.reason()).isNotBlank();
	}
}
