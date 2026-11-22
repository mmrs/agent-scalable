package capital.scalable.agent.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import capital.scalable.agent.security.LoopbackOnlyGuard.NonLoopbackBindingException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The server answers questions about a real brokerage account, so every case here is a way it
 * could have become reachable from off the machine.
 */
class LoopbackOnlyGuardTest {

	@ParameterizedTest
	@ValueSource(strings = { "127.0.0.1", "::1", "localhost", "127.0.0.2" })
	@DisplayName("a loopback address starts")
	void loopbackIsAccepted(String address) {
		assertThatCode(() -> LoopbackOnlyGuard.verify(address)).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@ValueSource(strings = { "0.0.0.0", "::", "192.168.1.10", "10.0.0.1", "example.com" })
	@DisplayName("anything reachable from off the machine refuses to start")
	void nonLoopbackIsRejected(String address) {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify(address));
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { "   " })
	@DisplayName("an unset address refuses to start, because Spring's default binds everything")
	void absentAddressIsRejected(String address) {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify(address));
	}

	@Test
	@DisplayName("an unresolvable host fails closed rather than being assumed local")
	void unresolvableFailsClosed() {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify("no-such-host.invalid"));
	}

	@Test
	@DisplayName("the failure names the address it rejected")
	void failureNamesTheAddress() {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify("0.0.0.0"))
				.satisfies(ex -> assertThat(ex.getMessage()).contains("0.0.0.0"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "0.0.0.0", "192.168.1.10" })
	@DisplayName("a console address off the machine refuses to start, naming the console's key")
	void nonLoopbackConsoleIsRejected(String address) {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify(LoopbackOnlyGuard.CONSOLE_ADDRESS_PROPERTY,
						address))
				.satisfies(ex -> assertThat(ex.getMessage()).contains("agent.console.address"));
	}

	@Test
	@DisplayName("an unset console address refuses to start")
	void absentConsoleAddressIsRejected() {
		assertThatExceptionOfType(NonLoopbackBindingException.class)
				.isThrownBy(() -> LoopbackOnlyGuard.verify(LoopbackOnlyGuard.CONSOLE_ADDRESS_PROPERTY,
						null));
	}
}
