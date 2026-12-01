package capital.scalable.agent.console;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.DispatcherType;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.util.WebUtils;

import capital.scalable.agent.BaseIT;
import capital.scalable.agent.console.service.LoginCodeDeliveryService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The console published under its app name, as Funnel delivers it: the mount stripped from the
 * path, so every link and redirect must put it back.
 *
 * <p>A mock server rather than ConsoleIT's real ports: this context differs by one setting, and a
 * second real one could not bind the port the first still holds. The local port is set by hand, so
 * the console's chain and the prefix still apply.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
		"spring.application.name=agent-scalable",
		"agent.console.login.email=owner@example.com",
		"agent.console.login.requests-per-window=10000",
		"agent.console.login.codes-per-hour=10000" })
@DisplayName("the console published under its app name")
class ConsolePrefixTest extends BaseIT {

	private static final String PREFIX = "/agent-scalable";

	private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

	private final List<String> codes = new ArrayList<>();

	@Autowired
	private MockMvc mvc;

	@MockitoBean
	private LoginCodeDeliveryService delivery;

	/** Runs each send at once, so the code is there when the redirect returns. */
	@MockitoBean
	private ConsoleCodeSender sender;

	@Value("${agent.console.port}")
	private int port;

	@BeforeEach
	void recordCodes() {
		this.codes.clear();
		doAnswer(call -> {
			call.<Runnable>getArgument(0).run();
			return true;
		}).when(this.sender).submit(any());
		when(this.delivery.emailConfigured()).thenReturn(true);
		when(this.delivery.send(any(), anyString(), anyString(), any())).thenAnswer(call -> {
			this.codes.add(call.getArgument(2));
			return true;
		});
	}

	/** On the console's port, as the connector would report it. */
	private RequestPostProcessor console() {
		return request -> {
			request.setLocalPort(this.port);
			return request;
		};
	}

	private MvcResult perform(MockHttpServletRequestBuilder request) throws Exception {
		return this.mvc.perform(request.with(console())).andReturn();
	}

	private static String csrf(MvcResult page) throws Exception {
		Matcher matcher = CSRF.matcher(page.getResponse().getContentAsString());
		assertThat(matcher.find()).as("a CSRF token").isTrue();
		return matcher.group(1);
	}

	@Test
	@DisplayName("a page asked for without a sign-in redirects to the sign-in under the name")
	void signInRedirectCarriesTheName() throws Exception {
		assertThat(perform(get("/console/settings")).getResponse().getRedirectedUrl())
				.isEqualTo(PREFIX + "/console/login");
	}

	@Test
	@DisplayName("forms, links and the reports frame carry the name; the remember-me cookie stays at /")
	void linksCarryTheName() throws Exception {
		MockHttpSession session = new MockHttpSession();
		MvcResult login = perform(get("/console/login").session(session));
		assertThat(login.getResponse().getContentAsString())
				.contains("action=\"" + PREFIX + "/console/login/send\"");

		MvcResult sent = perform(post("/console/login/send").session(session)
				.param("username", "owner@example.com").param("channel", "email")
				.param("_csrf", csrf(login)));
		assertThat(sent.getResponse().getRedirectedUrl()).startsWith(PREFIX + "/console/login/code");

		MvcResult codePage = perform(get("/console/login/code").session(session));
		MvcResult verified = perform(post("/console/login/verify").session(session)
				.param("token", this.codes.getLast()).param("_csrf", csrf(codePage)));
		assertThat(verified.getResponse().getRedirectedUrl()).isEqualTo(PREFIX + "/console/reports");
		assertThat(verified.getResponse().getHeaders("Set-Cookie")).anySatisfy(cookie ->
				assertThat(cookie).startsWith("console-remember=").contains("Path=/"));

		MockHttpSession signedIn = (MockHttpSession) verified.getRequest().getSession();
		String reports = perform(get("/console/reports").session(signedIn)).getResponse()
				.getContentAsString();
		assertThat(reports).contains("src=\"" + PREFIX + "/console/report/\"",
				"href=\"" + PREFIX + "/console/settings\"");
	}

	@Test
	@DisplayName("the not-found page's buttons stay under the name instead of leaving for the host's root")
	void errorPageLinksCarryTheName() throws Exception {
		MockHttpSession session = new MockHttpSession();
		MvcResult login = perform(get("/console/login").session(session));
		perform(post("/console/login/send").session(session).param("username", "owner@example.com")
				.param("channel", "email").param("_csrf", csrf(login)));
		MvcResult codePage = perform(get("/console/login/code").session(session));
		MvcResult verified = perform(post("/console/login/verify").session(session)
				.param("token", this.codes.getLast()).param("_csrf", csrf(codePage)));
		MockHttpSession signedIn = (MockHttpSession) verified.getRequest().getSession();

		// What the container does for a 404: the same request, dispatched again to /error.
		String page = perform(get("/error").session(signedIn).accept(MediaType.TEXT_HTML)
				.requestAttr(WebUtils.ERROR_REQUEST_URI_ATTRIBUTE, "/console/nope")
				.requestAttr(WebUtils.ERROR_STATUS_CODE_ATTRIBUTE, 404)
				.with(request -> {
					request.setDispatcherType(DispatcherType.ERROR);
					return request;
				})).getResponse().getContentAsString();

		assertThat(page).contains("href=\"" + PREFIX + "/console/reports\"",
				"href=\"" + PREFIX + "/console/settings\"");
	}

	@Test
	@DisplayName("an expired form goes back to its page under the name")
	void expiredFormsCarryTheName() throws Exception {
		MockHttpSession session = new MockHttpSession();
		perform(get("/console/login").session(session));
		MvcResult stale = perform(post("/console/login/send").session(session)
				.param("username", "owner@example.com").param("channel", "telegram")
				.param("_csrf", "from-before-a-restart"));

		assertThat(stale.getResponse().getRedirectedUrl()).isEqualTo(PREFIX + "/console/login?expired");
	}
}
