package capital.scalable.agent.config;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The shipped configuration carries 78 finance-symbol mappings, added by hand because most
 * holdings have no broker ticker. A port that bound them but never used them would report no
 * earnings at all while appearing to work — which is what this pins.
 */
class InstrumentOverridesTest extends capital.scalable.agent.BaseIT {

	@Autowired
	private AgentProperties properties;

	@Test
	@DisplayName("the real instrument overrides are bound, not silently dropped")
	void overridesAreBound() {
		assertThat(this.properties.instruments())
				.as("agent.toml carries per-instrument blocks; none reached the application")
				.isNotEmpty();
	}

	@Test
	@DisplayName("finance symbols survive the translation")
	void financeSymbolsBind() {
		long withSymbol = this.properties.instruments().stream()
				.filter(instrument -> instrument.financeSymbol() != null)
				.count();

		assertThat(withSymbol).as("no finance symbols bound — earnings would return nothing")
				.isGreaterThan(50);
	}

	@Test
	@DisplayName("a known mapping resolves to the symbol the market-data API uses")
	void knownMappingResolves() {
		AgentProperties.InstrumentProperties alphabet =
				this.properties.instrumentFor("US02079K3059");

		assertThat(alphabet.financeSymbol()).isEqualTo("GOOGL");
		// And it wins over an absent broker ticker, which is the case for most holdings.
		assertThat(alphabet.symbolOr(null)).isEqualTo("GOOGL");
	}

	@Test
	@DisplayName("an instrument with no overrides resolves to an empty set, not null")
	void unknownInstrumentIsEmpty() {
		AgentProperties.InstrumentProperties unknown = this.properties.instrumentFor("XX0000000000");

		assertThat(unknown).isNotNull();
		assertThat(unknown.isMuted()).isFalse();
		assertThat(unknown.symbolOr("FALLBACK")).isEqualTo("FALLBACK");
	}

	@Test
	@DisplayName("matching by ISIN ignores case")
	void isinMatchingIsCaseInsensitive() {
		assertThat(this.properties.instrumentFor("us02079k3059").financeSymbol())
				.isEqualTo("GOOGL");
	}

	@Test
	@DisplayName("a per-instrument threshold overrides only what it names")
	void thresholdOverrideIsPartial() {
		VerdictProperties base = new VerdictProperties(new BigDecimal("7"), new BigDecimal("-10"),
				new BigDecimal("50"), new BigDecimal("0.7"), new BigDecimal("0.5"),
				new BigDecimal("1.5"), new BigDecimal("3"));
		AgentProperties.InstrumentProperties override = new AgentProperties.InstrumentProperties(
				"X", "Name", null, null, null, new BigDecimal("25"), null);

		VerdictProperties applied = override.applyTo(base);

		assertThat(applied.sellProfitPct()).isEqualByComparingTo("25");
		// Everything unnamed is inherited rather than reset to a default.
		assertThat(applied.buyDipPct()).isEqualByComparingTo("-10");
		assertThat(applied.sellRealertUpPct()).isEqualByComparingTo("0.7");
	}

	@Test
	@DisplayName("no override means the base thresholds are returned unchanged")
	void noOverrideReturnsBase() {
		VerdictProperties base = new VerdictProperties(new BigDecimal("7"), new BigDecimal("-10"),
				null, null, null, null, null);

		assertThat(this.properties.instrumentFor("XX0000000000").applyTo(base)).isSameAs(base);
	}

	@Test
	@DisplayName("mute is honoured when present")
	void muteIsHonoured() {
		AgentProperties.InstrumentProperties muted = new AgentProperties.InstrumentProperties(
				"X", "Name", null, true, "not selling this one", null, null);

		assertThat(muted.isMuted()).isTrue();
		assertThat(muted.note()).isEqualTo("not selling this one");
	}
}
