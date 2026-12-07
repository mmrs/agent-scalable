package capital.scalable.agent.console;

import java.io.IOException;
import java.net.CookieManager;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import capital.scalable.agent.AgentServerApplication;
import capital.scalable.agent.BaseIT;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/**
 * Both ports, really bound, with a browser-like client: only a real connector reports the local
 * port the chains are matched on, and only real cookies show what a session survives.
 *
 * <p>Redeclares BaseIT's properties because a web environment cannot be changed any other way;
 * the database and the clean-state hook are still BaseIT's. Delivery is the one stand-in, and it
 * records the codes it was handed instead of mailing them.
 */
@SpringBootTest(
		classes = AgentServerApplication.class,
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"agent.security.token=" + ConsoleIT.TOKEN,
				"agent.monitor.enabled=false",
				"agent.broker.fixtures=tests/fixtures",
				"spring.mongodb.database=agent_base_it",
				"agent.console.login.email=" + ConsoleIT.USER,
				// The suite signs in many times from one address; the limits have unit tests.
				"agent.console.login.requests-per-window=10000",
				"agent.console.login.codes-per-hour=10000",
				"agent.console.login.settings-codes-per-hour=10000",
				"agent.console.login.codes-per-day=10000",
		})
abstract class ConsoleIT extends BaseIT {

	static final String TOKEN = "test-token-that-is-long-enough-32ch";

	static final String USER = "owner@example.com";

	static final int CONSOLE_PORT = freePort();

	private static final Path CONFIGURED_ROOT = tempDirectory();

	private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

	/** Every code handed to delivery, newest last. */
	final List<String> codes = new ArrayList<>();

	@LocalServerPort
	int mcpPort;

	@MockitoBean
	LoginCodeDeliveryService delivery;

	/** Runs each send at once, so a test reads the code the moment the redirect returns. */
	@MockitoBean
	ConsoleCodeSender sender;

	/** A client with its own cookie jar, so a test can hold several devices at once. */
	record Browser(HttpClient client, CookieManager cookies) {

		static Browser fresh() {
			CookieManager cookies = new CookieManager();
			return new Browser(HttpClient.newBuilder()
					.cookieHandler(cookies)
					.followRedirects(HttpClient.Redirect.NEVER)
					.connectTimeout(Duration.ofSeconds(5))
					.build(), cookies);
		}

		/** The named cookie's value, or null. */
		String cookie(String name) {
			return this.cookies.getCookieStore().getCookies().stream()
					.filter(cookie -> cookie.getName().equals(name))
					.map(java.net.HttpCookie::getValue)
					.findFirst().orElse(null);
		}

		/** Drops a cookie, as a restart drops the in-memory session it names. */
		void forget(String name) {
			this.cookies.getCookieStore().getCookies().stream()
					.filter(cookie -> cookie.getName().equals(name))
					.toList()
					.forEach(cookie -> this.cookies.getCookieStore().getURIs()
							.forEach(uri -> this.cookies.getCookieStore().remove(uri, cookie)));
			this.cookies.getCookieStore().getCookies().stream()
					.filter(cookie -> cookie.getName().equals(name))
					.toList()
					.forEach(cookie -> this.cookies.getCookieStore().remove(null, cookie));
		}

		/** Puts a cookie into this jar, as a thief would. */
		void plant(String name, String value, int port) {
			java.net.HttpCookie cookie = new java.net.HttpCookie(name, value);
			cookie.setPath("/");
			cookie.setVersion(0);
			this.cookies.getCookieStore().add(URI.create("http://127.0.0.1:" + port + "/"), cookie);
		}
	}

	static final String SESSION = "console";

	static final String REMEMBER = "console-remember";

	Browser browser = Browser.fresh();

	/** The User-Agent every request sends, or none; set to play a different kind of device. */
	String agent;

	@DynamicPropertySource
	static void console(DynamicPropertyRegistry registry) {
		registry.add("agent.console.port", () -> CONSOLE_PORT);
		registry.add("agent.reports.output-dir", CONFIGURED_ROOT::toString);
	}

	@BeforeEach
	void recordCodes() {
		this.codes.clear();
		doAnswer(call -> {
			call.<Runnable>getArgument(0).run();
			return true;
		}).when(this.sender).submit(any());
		// A configured sender, so a request for email goes by email; a test may say otherwise.
		when(this.delivery.emailConfigured()).thenReturn(true);
		when(this.delivery.send(any(), anyString(), anyString(), any())).thenAnswer(call -> {
			this.codes.add(call.getArgument(2));
			return true;
		});
	}

	/** Requests a code for the address and returns the redirect it got. */
	HttpResponse<String> requestCode(String address, String channel) throws Exception {
		String csrf = csrf("/console/login");
		return form(CONSOLE_PORT, "/console/login/send",
				Map.of("username", address, "channel", channel, "_csrf", csrf));
	}

	HttpResponse<String> enterCode(String code) throws Exception {
		String csrf = csrf("/console/login/code");
		return form(CONSOLE_PORT, "/console/login/verify", Map.of("token", code, "_csrf", csrf));
	}

	/** Signs the configured user in on this browser. */
	void signIn() throws Exception {
		requestCode(USER, "email");
		HttpResponse<String> verified = enterCode(this.codes.getLast());
		assertThat(verified.statusCode()).isEqualTo(302);
		assertThat(verified.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/reports"));
	}

	String csrf(String page) throws Exception {
		HttpResponse<String> response = get(CONSOLE_PORT, page, false);
		Matcher matcher = CSRF.matcher(response.body());
		assertThat(matcher.find()).as("a CSRF token on %s", page).isTrue();
		return matcher.group(1);
	}

	HttpResponse<String> get(int port, String path, boolean token) throws Exception {
		return send(port, path, token, HttpRequest.BodyPublishers.noBody(), "GET", "application/json");
	}

	HttpResponse<String> post(int port, String path, boolean token, String body) throws Exception {
		return send(port, path, token, HttpRequest.BodyPublishers.ofString(body), "POST", "application/json");
	}

	HttpResponse<String> form(int port, String path, Map<String, String> fields) throws Exception {
		String body = fields.entrySet().stream()
				.map(field -> field.getKey() + "=" + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
				.collect(Collectors.joining("&"));
		return send(port, path, false, HttpRequest.BodyPublishers.ofString(body), "POST",
				"application/x-www-form-urlencoded");
	}

	private HttpResponse<String> send(int port, String path, boolean token,
			HttpRequest.BodyPublisher body, String method, String contentType) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.method(method, body)
				.header("Content-Type", contentType)
				.header("Accept", "application/json, text/event-stream, text/html");
		if (Objects.nonNull(this.agent)) {
			request.header("User-Agent", this.agent);
		}
		if (token) {
			request.header("Authorization", "Bearer " + TOKEN);
		}
		return this.browser.client().send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	static Path archiveRoot(Path root) throws IOException {
		Files.createDirectories(root.resolve("Portfolio Brief"));
		Files.writeString(root.resolve("index.html"), "<a href=\"Portfolio%20Brief/brief.html\">brief</a>");
		Files.writeString(root.resolve("Portfolio Brief/brief.html"), "the brief");
		Files.writeString(root.resolveSibling("outside.txt"), "outside the archive");
		return root;
	}

	private static int freePort() {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static Path tempDirectory() {
		try {
			return Files.createTempDirectory("console-archive").resolve("output");
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}
}
