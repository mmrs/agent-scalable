package capital.scalable.agent.market.client;

import java.util.List;
import java.net.ServerSocket;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * A logo is decoration. Every failure path must end in a report that renders without one.
 */
class LogoCacheTest {

	private static LogoCache cache(Path directory) {
		return new LogoCache(directory, "https://logos.invalid/{isin}", 262_144,
				Duration.ofMillis(200));
	}

	@Test
	@DisplayName("a cached logo is served without a request")
	void servesFromCache(@TempDir Path directory) throws Exception {
		byte[] stored = { 1, 2, 3, 4 };
		Files.write(directory.resolve("US0378331005.img"), stored);

		// The URL is unreachable, so anything returned must have come from disk.
		assertThat(cache(directory).logoFor("US0378331005")).contains(stored);
	}

	@Test
	@DisplayName("an unreachable source yields no logo rather than an error")
	void unreachableIsEmpty(@TempDir Path directory) {
		assertThat(cache(directory).logoFor("US0378331005")).isEmpty();
	}

	@Test
	@DisplayName("nothing throws, whatever happens")
	void neverThrows(@TempDir Path directory) {
		assertThatCode(() -> cache(directory).logoFor("US0378331005")).doesNotThrowAnyException();
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = {
			"", "TOO-SHORT", "../../etc/passwd", "US0378331005X", "US0378331005/../..",
			"US03783310 5", "https://elsewhere.invalid/x" })
	@DisplayName("anything that is not an ISIN is refused before it reaches a URL")
	void refusesNonIsins(String isin, @TempDir Path directory) {
		// The value is interpolated into a URL path, so a traversal sequence or a whole URL must
		// never get that far.
		assertThat(cache(directory).logoFor(isin)).isEmpty();
	}

	@Test
	@DisplayName("a refused ISIN writes nothing to the cache directory")
	void refusedIsinLeavesNoFile(@TempDir Path directory) throws Exception {
		cache(directory).logoFor("../../etc/passwd");

		assertThat(Files.list(directory)).isEmpty();
	}

	@Test
	@DisplayName("a plausible ISIN is twelve alphanumerics, nothing else")
	void isinShape() {
		assertThat(LogoCache.isPlausibleIsin("US0378331005")).isTrue();
		assertThat(LogoCache.isPlausibleIsin("ie00bk5bqt80")).isTrue();
		assertThat(LogoCache.isPlausibleIsin("US037833100")).isFalse();
		assertThat(LogoCache.isPlausibleIsin("US03783310_5")).isFalse();
	}

	/**
	 * The check accepts a stripped, upper-cased copy, so these reach the request. Resolving the
	 * original instead put the padding into the URI — and a space there is an IllegalArgumentException
	 * out of URI.create, which no handler on this path catches.
	 */
	@ParameterizedTest
	@ValueSource(strings = { " US0378331005 ", "us0378331005", "\tUS0378331005\n" })
	@DisplayName("an ISIN the check accepted is read under one spelling, and never throws")
	void acceptedIsinsUseOneSpelling(String isin, @TempDir Path directory) throws Exception {
		byte[] stored = { 1, 2, 3, 4 };
		Files.write(directory.resolve("US0378331005.img"), stored);

		// The URL is unreachable, so a value that reached it would fail rather than return the file.
		assertThat(cache(directory).logoFor(isin)).contains(stored);
	}

	@Test
	@DisplayName("an unreadable cache file falls back rather than failing")
	void unreadableCacheIsSurvivable(@TempDir Path directory) throws Exception {
		Path corrupt = directory.resolve("US0378331005.img");
		Files.createDirectory(corrupt);   // a directory where a file is expected

		assertThat(cache(directory).logoFor("US0378331005")).isEmpty();
	}

	@Test
	@DisplayName("the type is sniffed from the content, not trusted from the source")
	void mimeIsSniffed() {
		byte[] png = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };

		assertThat(LogoCache.mimeOf(png)).isEqualTo("image/png");
		assertThat(LogoCache.mimeOf("<svg/>".getBytes())).isEqualTo("image/svg+xml");
		// Too short to be a PNG header — must not read past the end.
		assertThat(LogoCache.mimeOf(new byte[] { 1, 2 })).isEqualTo("image/svg+xml");
	}

	@Test
	@DisplayName("collecting for a page never holds it, even when the source does not answer")
	void collectingDoesNotWait(@TempDir Path directory) throws Exception {
		try (ServerSocket silent = new ServerSocket(0)) {   // accepts, and never answers
			LogoCache cache = new LogoCache(directory, "http://127.0.0.1:" + silent.getLocalPort() + "/{isin}",
					262_144, Duration.ofSeconds(2));
			long before = System.nanoTime();

			cache.collect(List.of("US0378331005", "US67066G1040"));

			assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(1));
		}
	}

	@Test
	@DisplayName("an unreachable source is retried, because that is the network answering, not the source")
	void unreachableIsRetried(@TempDir Path directory) throws Exception {
		// The negative cache must not turn one outage during one report build into a logo that is
		// missing for the life of the process. `.invalid` never resolves, so every call fails.
		LogoCache cache = cache(directory);

		assertThat(cache.logoFor("US0378331005")).isEmpty();
		assertThat(cache.logoFor("US0378331005")).isEmpty();

		// Nothing was remembered, so a later call still tries — the observable proof is that a
		// logo appearing on disk in the meantime is served rather than suppressed.
		byte[] arrived = { 1, 2, 3, 4 };
		Files.write(directory.resolve("US0378331005.img"), arrived);

		assertThat(cache.logoFor("US0378331005")).contains(arrived);
	}

	@Test
	@DisplayName("a source with no logo for a name is asked once, not once per report")
	void missesAreNotRefetched(@TempDir Path directory) throws Exception {
		// Only successes are cached on disk, so without this the P&L — which names every
		// instrument ever sold — would pay the full timeout for the same absent logo on every
		// build, for ever.
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			requests.incrementAndGet();
			exchange.sendResponseHeaders(404, -1);
			exchange.close();
		});
		server.start();
		try {
			LogoCache cache = new LogoCache(directory,
					"http://127.0.0.1:" + server.getAddress().getPort() + "/{isin}", 262_144,
					Duration.ofSeconds(2));

			assertThat(cache.logoFor("US0378331005")).isEmpty();
			assertThat(cache.logoFor("US0378331005")).isEmpty();
			assertThat(cache.logoFor("US0378331005")).isEmpty();

			assertThat(requests).hasValue(1);
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	@DisplayName("a deleted logo is fetched again, so the cache is disposable and nothing breaks without it")
	void deletedLogoIsRefetched(@TempDir Path directory) throws Exception {
		AtomicInteger requests = new AtomicInteger();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			requests.incrementAndGet();
			byte[] png = { (byte) 0x89, 'P', 'N', 'G', 1, 2, 3 };
			exchange.sendResponseHeaders(200, png.length);
			exchange.getResponseBody().write(png);
			exchange.close();
		});
		server.start();
		try {
			LogoCache cache = new LogoCache(directory,
					"http://127.0.0.1:" + server.getAddress().getPort() + "/{isin}", 262_144,
					Duration.ofSeconds(2));

			assertThat(cache.logoFor("US0378331005")).isPresent();
			assertThat(cache.logoFor("US0378331005")).isPresent();
			assertThat(requests).as("the second read came from disk").hasValue(1);

			try (var files = java.nio.file.Files.list(directory)) {
				files.forEach(file -> file.toFile().delete());
			}

			assertThat(cache.logoFor("US0378331005")).as("the page still gets its logo").isPresent();
			assertThat(requests).as("and it was fetched again").hasValue(2);
		}
		finally {
			server.stop(0);
		}
	}

	@Test
	@DisplayName("a fetched logo is kept whole, with nothing left beside it")
	void keepsAFetchedLogo(@TempDir Path directory) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			exchange.sendResponseHeaders(200, 3);
			exchange.getResponseBody().write(new byte[] { 1, 2, 3 });
			exchange.close();
		});
		server.start();
		try {
			LogoCache cache = new LogoCache(directory,
					"http://127.0.0.1:" + server.getAddress().getPort() + "/{isin}", 262_144, Duration.ofSeconds(5));

			assertThat(cache.logoFor("US0378331005")).contains(new byte[] { 1, 2, 3 });
			assertThat(cache.cachedLogo("US0378331005")).contains(new byte[] { 1, 2, 3 });
			assertThat(directory.toFile().list()).containsExactly("US0378331005.img");
		}
		finally {
			server.stop(0);
		}
	}
}
