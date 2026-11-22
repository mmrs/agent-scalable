package capital.scalable.agent.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.util.StringUtils;

/**
 * Refuses to start unless the server is bound to a loopback address.
 *
 * <p>Configuration alone is no guarantee: a command-line or environment override would silently
 * expose a server that answers questions about someone's brokerage account. So the check lives in
 * code, runs before the web server exists, and names the address it rejected.
 *
 * <p>An absent address is also refused. Spring's default is to bind every interface, so
 * "unset" is the most dangerous value there is.
 *
 * <p>The console's address gets the same check. Its sign-in is only a gate if Funnel is the
 * only way to reach it.
 */
public class LoopbackOnlyGuard implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

	static final String ADDRESS_PROPERTY = "server.address";

	static final String CONSOLE_ADDRESS_PROPERTY = "agent.console.address";

	@Override
	public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
		verify(event.getEnvironment().getProperty(ADDRESS_PROPERTY));
		verify(CONSOLE_ADDRESS_PROPERTY, event.getEnvironment().getProperty(CONSOLE_ADDRESS_PROPERTY));
	}

	static void verify(String configured) {
		verify(ADDRESS_PROPERTY, configured);
	}

	static void verify(String property, String configured) {
		if (!StringUtils.hasText(configured)) {
			throw new NonLoopbackBindingException(
					property + " is not set. Spring binds every interface by default, so this "
							+ "must name a loopback address explicitly.");
		}
		if (!isLoopback(configured)) {
			throw new NonLoopbackBindingException(
					property + " is '" + configured + "', which is not a loopback address. "
							+ "This server exposes portfolio data and must never leave the local machine.");
		}
	}

	private static boolean isLoopback(String address) {
		try {
			return InetAddress.getByName(address).isLoopbackAddress();
		}
		catch (UnknownHostException ex) {
			// Unresolvable is not provably local, and this check fails closed.
			return false;
		}
	}

	/** Startup failure: the configured bind address would have exposed the server. */
	public static class NonLoopbackBindingException extends IllegalStateException {

		NonLoopbackBindingException(String message) {
			super(message);
		}
	}
}
