package capital.scalable.agent.config;

import java.util.Optional;

/**
 * Maps an ISIN to the market-data symbol its quotes and earnings are served under.
 *
 * <p>A seam, not a client: the instrument table sits below the market domain and must not reach
 * into it.
 *
 * <p>The wired implementation delegates to the finance API's ISIN search, which is exact — an
 * ISIN names one instrument, so this is not the name-guessing {@code InstrumentEntity#discovered}
 * refuses to do.
 */
@FunctionalInterface
public interface SymbolResolver {

	/** Empty when the provider knows nothing for the ISIN. */
	Optional<String> resolve(String isin);
}
