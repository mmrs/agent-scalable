package capital.scalable.agent.market.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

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

	@Test
	@DisplayName("an unreadable cache file falls back rather than failing")
	void unreadableCacheIsSurvivable(@TempDir Path directory) throws Exception {
		Path corrupt = directory.resolve("US0378331005.img");
		Files.createDirectory(corrupt);   // a directory where a file is expected

		assertThat(cache(directory).logoFor("US0378331005")).isEmpty();
	}

	@Test
	@DisplayName("a cached logo becomes an embeddable data URI")
	void producesDataUri(@TempDir Path directory) throws Exception {
		byte[] png = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3 };
		Files.write(directory.resolve("US0378331005.img"), png);

		assertThat(cache(directory).dataUriFor("US0378331005"))
				.hasValueSatisfying(uri -> assertThat(uri).startsWith("data:image/png;base64,"));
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
	@DisplayName("no logo means no URI, so a report simply renders without one")
	void missingLogoIsEmpty(@TempDir Path directory) {
		assertThat(cache(directory).dataUriFor("US0378331005")).isEmpty();
	}
}
