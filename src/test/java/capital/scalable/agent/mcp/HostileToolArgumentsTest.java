package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tool arguments come from a model, so they can be anything.
 *
 * <p>Every existing test calls these tools the way a well-behaved caller would. That is the same
 * mistake as a crontab fixture containing only lines this agent wrote: it exercises the handling
 * of input the system produced itself.
 *
 * <p>An MCP host is a language model, and the arguments it sends are the least predictable input
 * this server takes.
 *
 * <p>The bar here is not that every input succeeds — a lookup for an instrument that does not exist
 * should fail, and say so. It is that failures are the tool's own, legible and specific, rather than
 * a null pointer or an unhandled exception surfacing as a transport error the host cannot act on.
 */
class HostileToolArgumentsTest extends BaseIT {

	@Autowired
	private PortfolioTools portfolio;

	@Autowired
	private ThresholdTools thresholds;

	@Test
	@DisplayName("an empty instrument is refused, not matched against something")
	void emptyInstrumentIsRefused() {
		// The dangerous failure is a blank matching the first holding by accident, so the answer
		// describes a position the caller never asked about.
		assertThatThrownBy(() -> this.portfolio.explainVerdict(""))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> this.portfolio.explainVerdict("   "))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("a null instrument fails as an argument problem, not a null pointer")
	void nullInstrumentIsHandled() {
		assertThatThrownBy(() -> this.portfolio.explainVerdict(null))
				.isNotInstanceOf(NullPointerException.class);
	}

	@Test
	@DisplayName("an absurdly long instrument does not match and does not hang")
	void hugeInstrumentIsRefused() {
		assertThatThrownBy(() -> this.portfolio.explainVerdict("A".repeat(100_000)))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("regex metacharacters are matched literally, not compiled")
	void metacharactersAreNotAPattern() {
		// A caller sending ".*" must not match every holding — that would answer about an
		// arbitrary position while looking like a successful lookup.
		assertThatThrownBy(() -> this.portfolio.explainVerdict(".*"))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("a tool taking no arguments cannot be confused by any")
	void argumentlessToolIsStable() {
		// Included as the control: not every tool has an attack surface, and asserting that this
		// one answers is what makes the refusals above meaningful rather than a server that
		// refuses everything.
		assertThatCode(() -> this.thresholds.getThresholds()).doesNotThrowAnyException();
	}
}
