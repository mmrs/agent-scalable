package capital.scalable.agent.market.client;

import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import java.util.Collection;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Instrument logos, fetched once and kept.
 *
 * <p>Reports embed these, so a fetch happens while a user waits. Three limits, each for a specific
 * failure:
 *
 * <ul>
 * <li><b>A byte ceiling enforced while reading</b> — a {@code Content-Length} header trusts the
 * server; a read cap does not, and a CDN serving a hundred megabytes must not fill the disk.
 * <li><b>A timeout</b> — a report that never renders is worse than one without a logo.
 * <li><b>Cached by ISIN</b> — twenty-four holdings should not mean twenty-four requests a morning.
 * </ul>
 *
 * <p>A missing logo is never an error: every path returns empty and the report renders without it.
 */
public class LogoCache {

	private final Path directory;

	private final String urlTemplate;

	private final long maxBytes;

	private final Duration timeout;

	private final HttpClient http;

	/** ISINs the source had no logo for, so each is asked about once per process. */
	private final Set<String> unavailable = ConcurrentHashMap.newKeySet();

	private final AtomicBoolean collecting = new AtomicBoolean();

	/** Names the source did not answer for, asked after the others so one bad name holds up none. */
	private final Set<String> unreached = ConcurrentHashMap.newKeySet();

	/** The source itself is down by then. */
	private static final int UNREACHED_IN_A_ROW = 3;

	public LogoCache(Path directory, String urlTemplate, long maxBytes, Duration timeout) {
		this.directory = directory;
		this.urlTemplate = urlTemplate;
		this.maxBytes = maxBytes;
		this.timeout = timeout;
		this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
	}

	/** The cached logo for an instrument, fetching it once if absent. */
	public Optional<byte[]> logoFor(String rawIsin) {
		if (Objects.isNull(rawIsin) || !isPlausibleIsin(rawIsin)) {
			// The ISIN goes into a URL path; anything unexpected is refused rather than encoded.
			return Optional.empty();
		}
		// The form the check accepted, not the form it arrived in: validating a stripped, upper-cased
		// copy and resolving the original put that padding into the URI, where a space throws out of
		// URI.create with nothing on this path to catch it. One spelling also means one cache entry.
		String isin = canonical(rawIsin);
		Path cached = this.directory.resolve(isin + ".img");
		if (Files.isReadable(cached)) {
			try {
				return Optional.of(Files.readAllBytes(cached));
			}
			catch (IOException ex) {
				return Optional.empty();
			}
		}
		if (this.unavailable.contains(isin)) {
			// Asked once per process, not once per report: the P&L names every instrument ever
			// sold, and an absent logo would otherwise cost its full timeout on every build.
			//
			// In memory rather than on disk, so a logo added later appears after a restart.
			return Optional.empty();
		}
		Attempt attempt = fetch(isin);
		if (!attempt.found()) {
			// Only a definite "no such logo" is remembered. A timeout or a refused connection is
			// the network, not an answer — remembering those would let one outage during one
			// report build suppress a logo for the life of the process.
			if (attempt.absent()) {
				this.unavailable.add(isin);
			}
			return Optional.empty();
		}
		store(cached, attempt.bytes());
		return Optional.of(attempt.bytes());
	}

	/**
	 * The logo already on disk, or empty. Never fetches, so a page can show what reports have
	 * already collected without making a network call of its own.
	 */
	public Optional<byte[]> cachedLogo(String rawIsin) {
		if (Objects.isNull(rawIsin) || !isPlausibleIsin(rawIsin)) {
			return Optional.empty();
		}
		Path cached = this.directory.resolve(canonical(rawIsin) + ".img");
		try {
			return Files.isReadable(cached) ? Optional.of(Files.readAllBytes(cached)) : Optional.empty();
		}
		catch (IOException ex) {
			return Optional.empty();
		}
	}

	/** What one fetch settled: the bytes, or whether the source answered that it has none. */
	private record Attempt(byte[] bytes, boolean absent) {

		static Attempt of(byte[] bytes) {
			return new Attempt(bytes, false);
		}

		boolean found() {
			return Objects.nonNull(this.bytes);
		}

		static final Attempt ABSENT = new Attempt(null, true);

		static final Attempt UNREACHABLE = new Attempt(null, false);
	}

	private Attempt fetch(String isin) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(this.urlTemplate.replace("{isin}", isin)))
				.timeout(this.timeout)
				.header("User-Agent", "sc-agent")
				.GET()
				.build();
		try {
			HttpResponse<InputStream> response =
					this.http.send(request, HttpResponse.BodyHandlers.ofInputStream());
			try (InputStream body = response.body()) {
				if (response.statusCode() == 429 || response.statusCode() / 100 == 5) {
					// The source did not answer the question; caching this as "no logo" makes a
					// one-minute outage permanent for every name asked during it.
					return Attempt.UNREACHABLE;
				}
				if (response.statusCode() / 100 != 2) {
					return Attempt.ABSENT;   // the source answered, and the answer is "no logo"
				}
				return readCapped(body).map(Attempt::of).orElse(Attempt.ABSENT);
			}
		}
		catch (IOException ex) {
			return Attempt.UNREACHABLE;   // a logo is decoration; the report still renders
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			return Attempt.UNREACHABLE;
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
			// Moved into place whole: a half-written file would be served for good.
			Path partial = Files.createTempFile(target.getParent(), "logo-", ".partial");
			try {
				Files.write(partial, bytes);
				Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
			}
			finally {
				Files.deleteIfExists(partial);   // gone already once moved
			}
		}
		catch (IOException ex) {
			// An uncacheable logo is still a usable one; the next report just fetches again.
		}
	}

	/**
	 * Fetches the missing logos of these names beside the caller, one run at a time.
	 *
	 * <p>A page is built while this is asked, and an unreachable source once held it for a timeout per
	 * name. Three in a row that cannot be reached end the run; the next page asks again, those last.
	 */
	public void collect(Collection<String> isins) {
		List<String> missing = isins.stream().filter(Objects::nonNull).distinct()
				.filter(isin -> cachedLogo(isin).isEmpty())
				.sorted(Comparator.comparing(this.unreached::contains)).toList();
		if (missing.isEmpty() || !this.collecting.compareAndSet(false, true)) {
			return;
		}
		Thread.ofVirtual().name("logos").start(() -> {
			try {
				int inARow = 0;
				for (String isin : missing) {
					if (logoFor(isin).isPresent() || !isPlausibleIsin(isin)
							|| this.unavailable.contains(canonical(isin))) {
						this.unreached.remove(isin);
						inARow = 0;
						continue;
					}
					this.unreached.add(isin);
					if (++inARow == UNREACHED_IN_A_ROW) {
						return;
					}
				}
			}
			finally {
				this.collecting.set(false);
			}
		});
	}

	/** Sniffed from the content, because the CDN's declared type is not always right. */
	public static String mimeOf(byte[] bytes) {
		byte[] png = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n' };
		if (bytes.length >= png.length
				&& Arrays.equals(bytes, 0, png.length, png, 0, png.length)) {
			return "image/png";
		}
		return "image/svg+xml";
	}

	/** The one spelling used for the cache filename and the request, once the check has passed. */
	static String canonical(String isin) {
		return isin.strip().toUpperCase(Locale.ROOT);
	}

	/** Twelve alphanumerics. Anything else is not an ISIN and does not belong in a URL. */
	static boolean isPlausibleIsin(String isin) {
		String candidate = canonical(isin);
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
