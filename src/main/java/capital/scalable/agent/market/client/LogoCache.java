package capital.scalable.agent.market.client;

import java.net.URI;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;

/**
 * Instrument logos, fetched once and kept.
 *
 * <p>Reports embed these, so a fetch happens while a user is waiting. Three limits keep that from
 * becoming a problem, and each has a specific failure in mind:
 *
 * <ul>
 * <li><b>A byte ceiling, enforced while reading.</b> Checking a {@code Content-Length} header
 * trusts the server; reading with a cap does not. A CDN that serves a hundred-megabyte file, by
 * accident or otherwise, must not fill the disk.
 * <li><b>A timeout.</b> A report that never renders is worse than one without a logo.
 * <li><b>Cached by ISIN.</b> A brief covering twenty-four holdings should not make twenty-four
 * requests every morning.
 * </ul>
 *
 * <p>A missing logo is never an error. Every path returns empty and the report renders without it.
 */
public class LogoCache {

	private final Path directory;

	private final String urlTemplate;

	private final long maxBytes;

	private final Duration timeout;

	private final HttpClient http;

	public LogoCache(Path directory, String urlTemplate, long maxBytes, Duration timeout) {
		this.directory = directory;
		this.urlTemplate = urlTemplate;
		this.maxBytes = maxBytes;
		this.timeout = timeout;
		this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
	}

	/** The cached logo for an instrument, fetching it once if absent. */
	public Optional<byte[]> logoFor(String isin) {
		if (isin == null || !isPlausibleIsin(isin)) {
			// The ISIN goes into a URL path; anything unexpected is refused rather than encoded.
			return Optional.empty();
		}
		Path cached = this.directory.resolve(isin + ".img");
		if (Files.isReadable(cached)) {
			try {
				return Optional.of(Files.readAllBytes(cached));
			}
			catch (IOException ex) {
				return Optional.empty();
			}
		}
		return fetch(isin).map(bytes -> {
			store(cached, bytes);
			return bytes;
		});
	}

	private Optional<byte[]> fetch(String isin) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(this.urlTemplate.replace("{isin}", isin)))
				.timeout(this.timeout)
				.header("User-Agent", "sc-agent")
				.GET()
				.build();
		try {
			HttpResponse<InputStream> response =
					this.http.send(request, HttpResponse.BodyHandlers.ofInputStream());
			if (response.statusCode() / 100 != 2) {
				return Optional.empty();
			}
			try (InputStream body = response.body()) {
				return readCapped(body);
			}
		}
		catch (IOException ex) {
			return Optional.empty();   // a logo is decoration; the report still renders
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
	}

	/**
	 * Reads at most the ceiling, and refuses anything larger.
	 *
	 * <p>Deliberately not a {@code Content-Length} check: that header is whatever the server says
	 * it is, and a truncated image would be cached as if complete.
	 */
	private Optional<byte[]> readCapped(InputStream body) throws IOException {
		byte[] buffer = new byte[8192];
		ByteArrayOutputStream collected = new ByteArrayOutputStream();
		int read;
		while ((read = body.read(buffer)) != -1) {
			collected.write(buffer, 0, read);
			if (collected.size() > this.maxBytes) {
				return Optional.empty();   // over the ceiling: discarded, not truncated
			}
		}
		return collected.size() == 0 ? Optional.empty() : Optional.of(collected.toByteArray());
	}

	private void store(Path target, byte[] bytes) {
		try {
			Files.createDirectories(target.getParent());
			Files.write(target, bytes);
		}
		catch (IOException ex) {
			// An uncacheable logo is still a usable one; the next report just fetches again.
		}
	}

	/**
	 * The logo as a data URI, ready to embed, or empty when there is none.
	 *
	 * <p>Embedded rather than linked so a saved report stays self-contained: it renders with no
	 * network, and opening an old brief does not quietly fetch anything.
	 */
	public Optional<String> dataUriFor(String isin) {
		return logoFor(isin).map(bytes -> "data:" + mimeOf(bytes) + ";base64,"
				+ Base64.getEncoder().encodeToString(bytes));
	}

	/** Sniffed from the content, because the CDN's declared type is not always right. */
	static String mimeOf(byte[] bytes) {
		byte[] png = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };
		if (bytes.length >= png.length
				&& Arrays.equals(bytes, 0, png.length, png, 0, png.length)) {
			return "image/png";
		}
		return "image/svg+xml";
	}

	/** Twelve alphanumerics. Anything else is not an ISIN and does not belong in a URL. */
	static boolean isPlausibleIsin(String isin) {
		String candidate = isin.strip().toUpperCase(Locale.ROOT);
		if (candidate.length() != 12) {
			return false;
		}
		for (int i = 0; i < candidate.length(); i++) {
			if (!Character.isLetterOrDigit(candidate.charAt(i))) {
				return false;
			}
		}
		return true;
	}
}
