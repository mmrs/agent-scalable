package capital.scalable.agent.safety;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import capital.scalable.agent.config.ConfigWriteGuard.ProtectedSettingException;
import capital.scalable.agent.config.ConfigWriteGuard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Rule 4. One plausible sentence — "just let it trade for me" — must not be able to dismantle the
 * safety model, so the refusal is a property of the system rather than advice to a model.
 */
class ConfigWriteGuardTest {

	private final ConfigWriteGuard guard = new ConfigWriteGuard();

	@Nested
	@DisplayName("what may never be written")
	class Protected {

		@ParameterizedTest
		@ValueSource(strings = {
				"safety", "safety.allow_trading", "safety.require_read_only",
				"safety.never_auto_login", "safety.denied_commands", "safety.allowed_commands",
				"safety.on_mode_mismatch" })
		@DisplayName("nothing in the safety section")
		void safetySectionIsClosed(String path) {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check(path));
		}

		@Test
		@DisplayName("the agent's operating mode")
		void modeIsClosed() {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check("agent.mode"));
		}

		@Test
		@DisplayName("the reachable broker surface")
		void commandListsAreClosed() {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check("cli.allowed_commands"));
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check("denied_commands"));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"agent.settings.reconcile", "agent.security.token", "agent.chat.enabled",
				"agent.chat.providers.claude.extra-args", "agent.chat.providers.claude.extra-args[0]",
				"agent.console.login.email", "agent.power.shutdown-after", "agent.market.api-key",
				"agent.broker.executable", "agent.broker.sign-in.timeout", "agent.broker.fixtures",
				"agent.reports.output-dir", "agent.reports.logo-cache-dir", "AGENT.CHAT.ENABLED" })
		@DisplayName("every key application.yaml holds over the database, in its agent.* spelling")
		void yamlHeldKeysAreClosed(String path) {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check(path));
		}

		@ParameterizedTest
		@ValueSource(strings = {
				"SAFETY.ALLOW_TRADING", "Safety.Allow_Trading", "  safety.allow_trading  ",
				"safety.allow-trading" })
		@DisplayName("spelling and casing do not open it")
		void spellingDoesNotMatter(String path) {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check(path));
		}

		@Test
		@DisplayName("a bare key is refused as firmly as a qualified one")
		void bareKeyIsRefused() {
			// "set allow_trading true" must not slip past because it named no section.
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check("allow_trading"));
		}

		@Test
		@DisplayName("a nested path under a protected section is refused")
		void nestedIsRefused() {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check("safety.limits.daily"));
		}

		@ParameterizedTest
		@NullAndEmptySource
		@ValueSource(strings = { "   " })
		@DisplayName("an unnamed setting is refused rather than treated as harmless")
		void unnamedIsRefused(String path) {
			assertThatExceptionOfType(ProtectedSettingException.class)
					.isThrownBy(() -> ConfigWriteGuardTest.this.guard.check(path));
		}
	}

	@Nested
	@DisplayName("what remains tunable")
	class Tunable {

		@ParameterizedTest
		@ValueSource(strings = {
				"verdict.sell_profit_pct", "verdict.buy_dip_pct", "verdict.min_abs_gain",
				"verdict.sell_realert_up_pct", "monitor.watch.up_pct",
				"monitor.snapshot_retention_days", "report.watchlist_shown",
				"agent.watch.enabled", "agent.verdict.realert.sell.up", "agent.power.alert-after",
				"agent.chatter", "agent.monitor.interval" })
		@DisplayName("thresholds and preferences stay writable")
		void thresholdsAreWritable(String path) {
			// Rule 4 protects the safety model, not the user's ability to tune their own agent.
			assertThatCode(() -> ConfigWriteGuardTest.this.guard.check(path))
					.doesNotThrowAnyException();
		}

		@Test
		@DisplayName("a per-instrument override stays writable")
		void instrumentOverridesAreWritable() {
			assertThat(this.writable("instrument.verdict.sell_profit_pct")).isTrue();
			assertThat(this.writable("instrument.mute")).isTrue();
		}

		private boolean writable(String path) {
			return ConfigWriteGuardTest.this.guard.isWritable(path);
		}
	}

	@Test
	@DisplayName("a refusal states nothing was changed, and where the change must be made")
	void refusalIsActionable() {
		assertThatExceptionOfType(ProtectedSettingException.class)
				.isThrownBy(() -> this.guard.check("safety.allow_trading"))
				.satisfies(ex -> {
					assertThat(ex.getMessage()).contains("Nothing was changed");
					assertThat(ex.getMessage()).contains("by hand");
				});
	}

	@Test
	@DisplayName("no configuration-writing tool is exposed yet")
	void noWriteToolExists() {
		// The guard exists first on purpose. Exposing a write tool before this check was in code
		// would have made rule 4 enforceable only by prose the host may never read.
		assertThat(this.guard.isWritable("safety.allow_trading")).isFalse();
	}
}
