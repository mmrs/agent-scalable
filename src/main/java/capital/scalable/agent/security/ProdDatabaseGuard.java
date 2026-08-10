package capital.scalable.agent.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Production must name its database explicitly, and it must not be localhost.
 *
 * <p>The dev/prod split exists so development never consumes the cloud tier's capacity — dev pins
 * {@code mongodb://localhost:27017/agent-scalable}, prod takes the Atlas URI from the environment. The
 * hazard is Spring's own default: with no URI configured, Mongo autoconfiguration quietly connects
 * to localhost. A prod launch that forgot the environment variable would therefore not fail — it
 * would run production monitoring against the developer database, alert state and all, and nothing
 * would look wrong until the machines were compared.
 *
 * <p>Same fail-closed pattern as the bearer token and the loopback bind: a misconfiguration is a
 * refusal to start, never a silent degradation.
 */
@Component
@Profile("prod")
public class ProdDatabaseGuard {

	public ProdDatabaseGuard(@Value("${spring.mongodb.uri:}") String uri) {
		if (uri == null || uri.isBlank()) {
			throw new IllegalStateException("The prod profile requires SPRING_MONGODB_URI. "
					+ "Without it Spring silently uses localhost — production state would land in "
					+ "the dev database. Export the Atlas URI, or run with "
					+ "--spring.profiles.active=dev.");
		}
		if (uri.contains("localhost") || uri.contains("127.0.0.1")) {
			throw new IllegalStateException("The prod profile is pointed at a local database ("
					+ redact(uri) + "). Use the dev profile for local work; prod exists so the "
					+ "cloud state is the one being written.");
		}
	}

	/** The URI embeds credentials; never echo it whole. */
	private static String redact(String uri) {
		int at = uri.indexOf('@');
		return at > 0 ? "…" + uri.substring(at) : uri;
	}
}
