package capital.scalable.agent.chat.service;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * The providers configured, by name, and which of them is ready to answer.
 *
 * <p>The static conditions — at least one provider, the default among them, every backend able to
 * report a refused tool — are checked here, once, so a misconfiguration ends the launch naming
 * the key rather than surfacing at the first question.
 *
 * <p>Startup is per provider and retried after a failure: one whose sign-in file did not exist
 * at boot becomes selectable the moment it does, with no restart.
 */
public class ChatProviderRegistryService {

	/**
	 * One configured provider.
	 *
	 * @param startup what must succeed before it may answer — the child's PATH, its home — run
	 *     once, and again after a failure
	 */
	public record Provider(String name, String cli, String model, AnswerBackendService backend,
			Runnable startup) {
	}

	private final Map<String, Provider> providers;

	private final String defaultName;

	private final Set<String> started = new HashSet<>();

	/** Why a provider's last startup attempt failed, so status can say so without retrying it. */
	private final Map<String, String> lastFailure = new LinkedHashMap<>();

	public ChatProviderRegistryService(String defaultName, Map<String, Provider> providers) {
		if (providers.isEmpty()) {
			throw new IllegalStateException("agent.chat.providers declares no provider; at least "
					+ "one is needed for the chat bridge to answer");
		}
		Map<String, Provider> sorted = new TreeMap<>(providers);
		if (!sorted.containsKey(defaultName)) {
			throw new IllegalStateException("agent.chat.default-provider names \"" + defaultName
					+ "\", which is not declared under agent.chat.providers (declared: "
					+ String.join(", ", sorted.keySet()) + ")");
		}
		sorted.forEach((name, provider) -> requirePerimeter(name, provider.backend()));
		this.providers = Collections.unmodifiableMap(sorted);
		this.defaultName = defaultName;
	}

	/**
	 * The condition the perimeter depends on, refused at startup rather than discovered one
	 * answer at a time.
	 *
	 * <p>A backend whose refusals cannot be told from successes would deliver an answer with a
	 * hole in it as a complete one — the failure that cannot be spotted downstream.
	 */
	static void requirePerimeter(String name, AnswerBackendService backend) {
		if (backend.capabilities().refusals() == AnswerBackendService.RefusalSignal.NONE) {
			throw new IllegalStateException("the \"" + name + "\" backend cannot report a refused "
					+ "tool call, so an answer missing a source would read as complete. It is not "
					+ "startable until it can.");
		}
	}

	public String defaultName() {
		return this.defaultName;
	}

	public Provider defaultProvider() {
		return this.providers.get(this.defaultName);
	}

	/** Every configured name, in order. */
	public List<String> names() {
		return List.copyOf(this.providers.keySet());
	}

	public Optional<Provider> find(String name) {
		return Optional.ofNullable(this.providers.get(name));
	}

	/**
	 * Runs the provider's startup, which only looks when everything is already in place.
	 *
	 * @return empty when the provider is ready to answer, else why it is not — a sentence
	 *     without its full stop, so a reply can continue it
	 */
	public synchronized Optional<String> unavailableReason(String name) {
		Provider provider = this.providers.get(name);
		if (Objects.isNull(provider)) {
			return Optional.of("no provider named \"" + name + "\" is configured");
		}
		try {
			// Every time, not once: it is a look when all is in place, and the host's own clean-up can
			// take a child's files from under a server that has run for days.
			provider.startup().run();
			this.started.add(name);
			this.lastFailure.remove(name);
			return Optional.empty();
		}
		catch (RuntimeException ex) {
			String reason = Objects.requireNonNullElse(ex.getMessage(),
					ex.getClass().getSimpleName());
			this.started.remove(name);
			this.lastFailure.put(name, reason);
			return Optional.of(reason);
		}
	}

	/**
	 * Every provider's readiness as already known, starting nothing.
	 *
	 * <p>For a caller reporting rather than answering. {@link #status()} starts a provider that
	 * has not started yet.
	 *
	 * <p>For the antigravity child that means creating a home, writing its registration and
	 * symlinking the user's sign-in — side effects a health read must not have, under a lock an
	 * answer in flight is holding.
	 */
	public synchronized Map<String, String> reported() {
		Map<String, String> status = new LinkedHashMap<>();
		for (String name : this.providers.keySet()) {
			if (this.started.contains(name)) {
				status.put(name, "");
			}
			else {
				status.put(name, Objects.requireNonNullElse(this.lastFailure.get(name),
						"not started yet — starts with the first question"));
			}
		}
		return status;
	}

	/** Every provider's readiness, name by name: empty when ready, else the reason it is not. */
	public Map<String, String> status() {
		Map<String, String> status = new LinkedHashMap<>();
		for (String name : this.providers.keySet()) {
			status.put(name, unavailableReason(name).orElse(""));
		}
		return status;
	}
}
