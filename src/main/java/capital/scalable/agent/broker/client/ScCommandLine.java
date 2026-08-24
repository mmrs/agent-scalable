package capital.scalable.agent.broker.client;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Builds the argument vector for one {@code sc} invocation.
 *
 * <p>Assembled from a checked command name plus named flags, never from a formatted string. There is
 * no positional slot, so a value such as an instrument identifier cannot carry a subcommand into the
 * invocation however it is spelled — the shape of the API is what makes that impossible.
 *
 * <p>No shell is involved either: the vector is handed to the process directly, so quoting,
 * globbing and {@code &&} have no meaning in a value.
 */
public final class ScCommandLine {

	private final String executable;

	private final String command;

	private final Map<String, Object> flags = new LinkedHashMap<>();

	public ScCommandLine(String executable, String command) {
		this.executable = executable;
		this.command = command;
	}

	/**
	 * A null value drops the flag; a boolean true adds it bare, false omits it; a collection
	 * repeats the flag once per element.
	 */
	public ScCommandLine flag(String name, Object value) {
		if (Objects.nonNull(value)) {
			this.flags.put(name, value);
		}
		return this;
	}

	public List<String> argv() {
		List<String> argv = new ArrayList<>();
		argv.add(this.executable);
		// The command is one or more words: "broker holdings" contributes two arguments.
		for (String word : this.command.strip().split("\\s+")) {
			if (!word.isEmpty()) {
				argv.add(word);
			}
		}
		this.flags.forEach((name, value) -> {
			if (value instanceof Boolean flagOnly) {
				if (flagOnly) {
					argv.add(toOption(name));
				}
				return;
			}
			// A repeatable option: `--type-filter` takes one value and is given several times,
			// which a joined string would turn into one unrecognised value.
			if (value instanceof Collection<?> values) {
				values.forEach(each -> {
					argv.add(toOption(name));
					argv.add(String.valueOf(each));
				});
				return;
			}
			argv.add(toOption(name));
			argv.add(String.valueOf(value));
		});
		// Every call is machine-readable; the envelope is the contract.
		argv.add("--json");
		return List.copyOf(argv);
	}

	public String command() {
		return this.command;
	}

	static String toOption(String name) {
		return "--" + name.replace('_', '-');
	}
}
