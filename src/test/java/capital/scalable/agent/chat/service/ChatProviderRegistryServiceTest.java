package capital.scalable.agent.chat.service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.ChatProviderRegistryService.Provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the registry refuses at startup, and how a provider that could not start is retried.
 *
 * <p>A backend that cannot say what it refused does not start: an answer with a hole in it
 * would read as complete, and nothing downstream could tell.
 */
class ChatProviderRegistryServiceTest {

	private static AnswerBackendService declaring(AnswerBackendService.RefusalSignal refusals) {
		return new AnswerBackendService() {

			@Override
			public Capabilities capabilities() {
				return new Capabilities(true, false, refusals);
			}

			@Override
			public Answer answer(String question, String resumeId) {
				return new Answer("ok", Usage.NONE, null, false);
			}
		};
	}

	private static Provider provider(String name, AnswerBackendService backend, Runnable startup) {
		return new Provider(name, name, "model-" + name, backend, startup);
	}

	private static Provider provider(String name) {
		return provider(name, declaring(AnswerBackendService.RefusalSignal.ENVELOPE), () -> { });
	}

	@Test
	@DisplayName("a backend reporting refusals in its envelope is startable")
	void envelopeRefusalsPass() {
		assertThatCode(() -> ChatProviderRegistryService.requirePerimeter("claude",
				declaring(AnswerBackendService.RefusalSignal.ENVELOPE)))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a backend reporting refusals on stderr is startable")
	void stderrRefusalsPass() {
		assertThatCode(() -> ChatProviderRegistryService.requirePerimeter("other",
				declaring(AnswerBackendService.RefusalSignal.STDERR)))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("a backend that cannot report a refusal is refused by name, at construction")
	void noRefusalSignalIsRefused() {
		Provider mystery = provider("mystery", declaring(AnswerBackendService.RefusalSignal.NONE),
				() -> { });

		assertThatThrownBy(() -> new ChatProviderRegistryService("mystery",
				Map.of("mystery", mystery)))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("\"mystery\"")
				.hasMessageContaining("not startable");
	}

	@Test
	@DisplayName("the default declaration is the full one, so a lambda backend is startable")
	void defaultDeclarationPasses() {
		AnswerBackendService lambda = (question, resume) ->
				new AnswerBackendService.Answer("ok", AnswerBackendService.Usage.NONE, null, false);

		assertThatCode(() -> ChatProviderRegistryService.requirePerimeter("lambda", lambda))
				.doesNotThrowAnyException();
	}

	@Test
	@DisplayName("no provider at all refuses to start")
	void emptyMapIsRefused() {
		assertThatThrownBy(() -> new ChatProviderRegistryService("claude", Map.of()))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("agent.chat.providers");
	}

	@Test
	@DisplayName("a default naming no declared provider refuses to start, naming both")
	void unknownDefaultIsRefused() {
		assertThatThrownBy(() -> new ChatProviderRegistryService("gemini",
				Map.of("claude", provider("claude"), "antigravity", provider("antigravity"))))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("agent.chat.default-provider")
				.hasMessageContaining("\"gemini\"")
				.hasMessageContaining("antigravity, claude");
	}

	@Test
	@DisplayName("names are listed in order, and the default is one of them")
	void namesAreOrdered() {
		ChatProviderRegistryService registry = new ChatProviderRegistryService("claude",
				Map.of("claude", provider("claude"), "antigravity", provider("antigravity")));

		assertThat(registry.names()).isEqualTo(List.of("antigravity", "claude"));
		assertThat(registry.defaultProvider().name()).isEqualTo("claude");
		assertThat(registry.find("nope")).isEmpty();
	}

	@Test
	@DisplayName("a startup that fails names why, and is retried until it succeeds — then looked at again each time")
	void failedStartupIsRetried() {
		AtomicInteger attempts = new AtomicInteger();
		Runnable flaky = () -> {
			if (attempts.incrementAndGet() < 2) {
				throw new IllegalStateException("no sign-in file yet");
			}
		};
		ChatProviderRegistryService registry = new ChatProviderRegistryService("claude",
				Map.of("claude", provider("claude"), "antigravity", provider("antigravity",
						declaring(AnswerBackendService.RefusalSignal.ENVELOPE), flaky)));

		assertThat(registry.unavailableReason("antigravity")).contains("no sign-in file yet");
		assertThat(registry.unavailableReason("antigravity")).as("the sign-in arrived").isEmpty();
		assertThat(registry.unavailableReason("antigravity")).isEmpty();
		assertThat(attempts).as("a started provider's files are checked again").hasValue(3);
		assertThat(registry.unavailableReason("nope").orElseThrow())
				.contains("no provider named \"nope\"");
	}

	@Test
	@DisplayName("the status names every provider, ready or not")
	void statusNamesEveryProvider() {
		ChatProviderRegistryService registry = new ChatProviderRegistryService("claude",
				Map.of("claude", provider("claude"), "antigravity", provider("antigravity",
						declaring(AnswerBackendService.RefusalSignal.ENVELOPE), () -> {
							throw new IllegalStateException("no sign-in file");
						})));

		assertThat(registry.status()).containsExactly(
				Map.entry("antigravity", "no sign-in file"), Map.entry("claude", ""));
	}
}
