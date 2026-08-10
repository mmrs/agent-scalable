package capital.scalable.agent.security;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.Environment;

/**
 * Refuses to start unless the server is bound to a loopback address.
 *
 * <p>Binding is configured in {@code application.yaml}, but configuration alone is not a
 * guarantee: a property override on the command line or in the environment would silently
 * expose a server that answers questions about someone's brokerage account. The check
 * therefore lives in code, runs before the web server is created, and names the address it
 * rejected.
 *
 * <p>An absent address is also refused. Spring's default is to bind every interface, so
 * "unset" is the most dangerous value there is.
 */
public class LoopbackOnlyGuard implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

	static final String ADDRESS_PROPERTY = "server.address";

	@Override
	public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
		verify(event.getEnvironment().getProperty(ADDRESS_PROPERTY));
	}

	static void verify(String configured) {
		if (configured == null || configured.isBlank()) {
			throw new NonLoopbackBindingException(
					"server.address is not set. Spring binds every interface by default, so this "
							+ "must name a loopback address explicitly.");
		}
		if (!isLoopback(configured)) {
			throw new NonLoopbackBindingException(
					"server.address is '" + configured + "', which is not a loopback address. "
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
