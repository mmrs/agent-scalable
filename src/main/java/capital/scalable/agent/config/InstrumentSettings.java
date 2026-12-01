package capital.scalable.agent.config;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.util.StringUtils;

/**
 * The effective settings for one instrument, however they are resolved.
 *
 * <p>Exists so no service has to know where a mute came from. Before this, six call sites each read
 * {@code instruments.yaml} directly, which is why a mute set from chat could not take effect at all:
 * there was no seam at which stored settings could arrive.
 *
 * <p>{@code InstrumentTableService} is the implementation the application runs. {@link #of} is for a
 * test that wants a fixed table and no store behind it.
 */
public interface InstrumentSettings {

	/** Never null: an instrument nobody has configured still has defaults. */
	AgentProperties.InstrumentProperties forIsin(String isin);

	/**
	 * Notice instruments on the account that the table does not cover, or covers without a name.
	 *
	 * <p>Called with every ISIN a read touched — holdings as well as watched names, since the trigger is
	 * "nothing knows about this", not "it is watched". A holding with no market-data symbol is invisible
	 * to earnings and news while the brief looks complete; this turns it into a row somebody can see.
	 *
	 * <p>Each ISIN carries the name the broker gave it, or null when it gave none.
	 *
	 * <p>A no-op by default, so a caller never has to ask which implementation it holds.
	 */
	default void observe(Map<String, String> namesByIsin) {
	}

	/** A fixed table, for a test with no store. A repeated ISIN takes its last entry. */
	static InstrumentSettings of(AgentProperties.InstrumentProperties... entries) {
		Map<String, AgentProperties.InstrumentProperties> table = Arrays.stream(entries)
				.collect(Collectors.toMap(entry -> entry.isin().toUpperCase(Locale.ROOT),
						Function.identity(), (first, second) -> second));
		return isin -> table.getOrDefault(
				StringUtils.hasText(isin) ? isin.toUpperCase(Locale.ROOT) : "",
				AgentProperties.InstrumentProperties.none(isin));
	}
}
