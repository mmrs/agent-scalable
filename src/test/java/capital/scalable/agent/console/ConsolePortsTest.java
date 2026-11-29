package capital.scalable.agent.console;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import capital.scalable.agent.reports.service.ReportArchiveService;

import static org.assertj.core.api.Assertions.assertThat;

/** Which paths each port answers, and what the report browser serves to a signed-in user. */
class ConsolePortsTest extends ConsoleIT {

	@Autowired
	private ReportArchiveService archive;

	@BeforeEach
	void writeArchive() throws Exception {
		archiveRoot(this.archive.root());
	}

	@Test
	@DisplayName("the console's pages go gzipped to a browser that accepts it; MCP's port is left as it was")
	void consoleIsCompressed() throws Exception {
		HttpRequest console = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + CONSOLE_PORT + "/console/login"))
				.header("Accept-Encoding", "gzip").GET().build();
		HttpResponse<byte[]> page = HttpClient.newHttpClient().send(console,
				HttpResponse.BodyHandlers.ofByteArray());

		assertThat(page.statusCode()).isEqualTo(200);
		assertThat(page.headers().firstValue("Content-Encoding")).hasValue("gzip");

		HttpRequest mcp = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + this.mcpPort + "/mcp"))
				.header("Accept-Encoding", "gzip").GET().build();
		assertThat(HttpClient.newHttpClient().send(mcp, HttpResponse.BodyHandlers.discarding())
				.headers().firstValue("Content-Encoding")).isEmpty();
	}

	@Test
	@DisplayName("MCP is refused on the console port, even with a valid token")
	void mcpIsNotOnTheConsolePort() throws Exception {
		assertThat(post(CONSOLE_PORT, "/mcp", true, "{}").statusCode()).isEqualTo(403);
		assertThat(get(CONSOLE_PORT, "/mcp", true).statusCode()).isEqualTo(403);
	}

	@Test
	@DisplayName("MCP still answers on its own port with the token, and only with it")
	void mcpAnswersOnItsPort() throws Exception {
		String initialize = """
				{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18",
				"capabilities":{},"clientInfo":{"name":"it","version":"0"}}}""";
		assertThat(post(this.mcpPort, "/mcp", false, initialize).statusCode()).isEqualTo(401);
		HttpResponse<String> admitted = post(this.mcpPort, "/mcp", true, initialize);
		assertThat(admitted.statusCode()).isEqualTo(200);
		assertThat(admitted.body()).contains("scalable-portfolio-monitor");
	}

	@Test
	@DisplayName("the console is refused on the MCP port, with or without a token")
	void consoleIsNotOnTheMcpPort() throws Exception {
		assertThat(get(this.mcpPort, "/console/report/", false).statusCode()).isEqualTo(401);
		assertThat(get(this.mcpPort, "/console/report/", true).statusCode()).isEqualTo(403);
		assertThat(get(this.mcpPort, "/console/login", true).statusCode()).isEqualTo(403);
		assertThat(get(this.mcpPort, "/", true).statusCode()).isEqualTo(403);
	}

	@Test
	@DisplayName("without a session, every console page leads to sign-in and shows nothing")
	void unsignedIsSentToSignIn() throws Exception {
		for (String page : new String[] { "/", "/console/reports", "/console/report/", "/console/report/index.html",
				"/console/report/Portfolio%20Brief/brief.html", "/console/profile" }) {
			HttpResponse<String> response = get(CONSOLE_PORT, page, false);
			assertThat(response.statusCode()).as(page).isEqualTo(302);
			assertThat(response.headers().firstValue("Location")).as(page)
					.hasValueSatisfying(location -> assertThat(location).endsWith("/console/login"));
			assertThat(response.body()).as(page).doesNotContain("brief");
		}
	}

	@Test
	@DisplayName("a redirect is relative, so no header the request carries can choose its host or scheme")
	void redirectsKeepTheProxysScheme() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(
						URI.create("http://127.0.0.1:" + CONSOLE_PORT + "/console/settings"))
				.header("X-Forwarded-Proto", "https")
				.header("X-Forwarded-For", "203.0.113.50")
				.header("X-Forwarded-Host", "evil.example")
				.header("X-Forwarded-Port", "8721")
				.GET().build();

		HttpResponse<String> response = this.browser.client().send(request,
				HttpResponse.BodyHandlers.ofString());

		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).isEqualTo("/console/login"));
	}

	@Test
	@DisplayName("the console root redirects a signed-in user to the report browser")
	void rootRedirects() throws Exception {
		signIn();
		HttpResponse<String> response = get(CONSOLE_PORT, "/", false);
		assertThat(response.statusCode()).isEqualTo(302);
		assertThat(response.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/reports"));
	}

	@Test
	@DisplayName("the index and a report it links to are served as written")
	void reportsAreServed() throws Exception {
		signIn();
		HttpResponse<String> index = get(CONSOLE_PORT, "/console/report/", false);
		assertThat(index.statusCode()).isEqualTo(200);
		assertThat(index.body()).contains("Portfolio%20Brief/brief.html");
		// The console reloads the index when this moves, as it does an open report.
		assertThat(index.headers().firstValue("Last-Modified")).isPresent();

		HttpResponse<String> brief = get(CONSOLE_PORT, "/console/report/Portfolio%20Brief/brief.html", false);
		assertThat(brief.statusCode()).isEqualTo(200);
		assertThat(brief.body()).isEqualTo("the brief");
		// What the open report's refresh reads, and why a rewritten report is never shown stale.
		assertThat(brief.headers().firstValue("Last-Modified")).isPresent();
		assertThat(brief.headers().firstValue("Cache-Control")).hasValueSatisfying(
				value -> assertThat(value).contains("no-cache"));
	}

	@Test
	@DisplayName("the reports page frames the archive under the drawer, and only the console may frame it")
	void reportsPageFramesTheArchive() throws Exception {
		signIn();
		HttpResponse<String> page = get(CONSOLE_PORT, "/console/reports", false);
		assertThat(page.statusCode()).isEqualTo(200);
		assertThat(page.body()).contains("<iframe", "/console/report/", "/console/settings",
				"/console/profile", "/console/logout");

		HttpResponse<String> index = get(CONSOLE_PORT, "/console/report/", false);
		assertThat(index.headers().firstValue("X-Frame-Options")).hasValue("SAMEORIGIN");
	}

	@Test
	@DisplayName("a path escaping the archive is refused, encoded or not")
	void traversalIsRefused() throws Exception {
		signIn();
		for (String escape : new String[] {
				"/console/report/%2e%2e/outside.txt",
				"/console/report/..%2foutside.txt",
				"/console/report/%2e%2e%2foutside.txt",
				"/console/report/Portfolio%20Brief/%2e%2e/%2e%2e/outside.txt" }) {
			HttpResponse<String> response = get(CONSOLE_PORT, escape, false);
			assertThat(response.body()).as(escape).doesNotContain("outside the archive");
			assertThat(response.statusCode()).as(escape).isNotEqualTo(200);
		}
	}

	@Test
	@DisplayName("writes to the archive are refused")
	void writesAreRefused() throws Exception {
		signIn();
		assertThat(post(CONSOLE_PORT, "/console/report/index.html", false, "{}").statusCode())
				.isGreaterThanOrEqualTo(400);
		assertThat(Files.readString(this.archive.root().resolve("index.html"))).contains("brief");
	}

	@Test
	@DisplayName("a form from before a restart goes back to its page, told it expired, not to a bare 403")
	void staleFormsAreSentBack() throws Exception {
		get(CONSOLE_PORT, "/console/login", false);
		HttpResponse<String> stale = form(CONSOLE_PORT, "/console/login/send",
				java.util.Map.of("username", USER, "channel", "telegram", "_csrf", "from-before-a-restart"));
		assertThat(stale.statusCode()).isEqualTo(302);
		assertThat(stale.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login?expired"));

		signIn();
		HttpResponse<String> settings = form(CONSOLE_PORT, "/console/settings/propose",
				java.util.Map.of("key", "agent.watch.enabled", "value", "true", "_csrf", "stale"));
		assertThat(settings.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/settings?expired"));
	}

	@Test
	@DisplayName("an unknown console page shows the console's own error page, not the framework's")
	void errorsUseTheConsolesPage() throws Exception {
		signIn();
		HttpResponse<String> missing = get(CONSOLE_PORT, "/console/no-such-page", false);

		assertThat(missing.body()).contains("Back to the reports").doesNotContain("Whitelabel");
	}

	@Test
	@DisplayName("console pages forbid posting or framing off this origin and leak no referrer")
	void pagesCarryTheirPolicy() throws Exception {
		HttpResponse<String> login = get(CONSOLE_PORT, "/console/login", false);

		assertThat(login.headers().firstValue("Content-Security-Policy")).hasValueSatisfying(csp ->
				assertThat(csp).contains("form-action 'self'", "frame-ancestors 'self'", "object-src 'none'"));
		assertThat(login.headers().firstValue("Referrer-Policy")).hasValue("same-origin");
	}
}
