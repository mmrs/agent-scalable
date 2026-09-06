package capital.scalable.agent.mcp;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.BaseIT;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the real application and exercises the MCP endpoint end to end.
 *
 * <p>Mongo autoconfiguration is excluded: this asserts transport and authentication, and requiring
 * a running database to prove a request is rejected would make the safety test the least reliable
 * one in the suite.
 */
class McpEndpointTest extends BaseIT {

	private static final String TOKEN = "test-token-that-is-long-enough-32ch";

	@Autowired
	private WebApplicationContext context;

	private MockMvc mvc() {
		return MockMvcBuilders.webAppContextSetup(this.context)
				.apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers
						.springSecurity())
				.build();
	}

	@Test
	@DisplayName("the application starts and registers the tool bean")
	void applicationStarts() {
		assertThat(this.context.getBean(ThresholdTools.class)).isNotNull();
	}

	@Test
	@DisplayName("the configured thresholds are returned from configuration, not invented")
	void thresholdsComeFromConfiguration() {
		ThresholdTools.Thresholds thresholds =
				this.context.getBean(ThresholdTools.class).getThresholds();
		assertThat(thresholds.sellProfitPct()).isPositive();
		assertThat(thresholds.buyDipPct()).isNegative();
		assertThat(thresholds.sell().up()).isNotEmpty();
		assertThat(thresholds.buy().down()).isNotEmpty();
	}

	@Test
	@DisplayName("an unauthenticated MCP request is rejected")
	void unauthenticatedRequestIsRejected() throws Exception {
		mvc().perform(post("/mcp")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""))
				.andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("a wrong token is rejected")
	void wrongTokenIsRejected() throws Exception {
		mvc().perform(post("/mcp")
						.header("Authorization", "Bearer not-the-configured-token-value-xx")
						.contentType(MediaType.APPLICATION_JSON)
						.content("""
								{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""))
				.andExpect(status().isUnauthorized());
	}

	@Test
	@DisplayName("an authenticated request reaches the MCP transport")
	void authenticatedRequestReachesTransport() throws Exception {
		int status = mvc().perform(post("/mcp")
						.header("Authorization", "Bearer " + TOKEN)
						.contentType(MediaType.APPLICATION_JSON)
						.accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
						.content("""
								{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""))
				.andReturn().getResponse().getStatus();
		// The transport may answer or negotiate, but it must no longer be an auth rejection.
		assertThat(status).isNotEqualTo(401);
	}

	@Test
	@DisplayName("no advertised tool ends the broker session, over the wire")
	void noSessionEndingToolOverTheWire() throws Exception {
		// The context scan in ChatCannotEndTheSessionTest says what is declared; this says what a
		// client is told. Initialise first — the streamable transport binds tools/list to the
		// session it issued.
		MockHttpServletResponse initialised = mvc().perform(post("/mcp")
						.header("Authorization", "Bearer " + TOKEN)
						.contentType(MediaType.APPLICATION_JSON)
						.accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
						.content("""
								{"jsonrpc":"2.0","id":1,"method":"initialize","params":{
								  "protocolVersion":"2024-11-05",
								  "capabilities":{},
								  "clientInfo":{"name":"probe","version":"1"}}}"""))
				.andReturn().getResponse();
		MockHttpServletRequestBuilder list = post("/mcp")
				.header("Authorization", "Bearer " + TOKEN)
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
				.content("""
						{"jsonrpc":"2.0","id":2,"method":"tools/list"}""");
		String session = initialised.getHeader("Mcp-Session-Id");
		if (session != null) {
			list.header("Mcp-Session-Id", session);
		}

		String body = mvc().perform(list).andReturn().getResponse().getContentAsString();

		assertThat(body).as("the list must be a real list").contains("broker_session_status");
		assertThat(body).doesNotContain("broker_session_end");
	}

	@Test
	@DisplayName("the server identifies itself with the configured name and version")
	void serverInfoComesFromConfiguration() throws Exception {
		// Configuration correctness is not configuration effect. `spring.ai.mcp.server.name` and
		// `.version` exist as keys, but the only way to know they are in force is to ask the server
		// who it is.
		//
		// Same lesson as the Mongo URI, which was set under a prefix that bound nothing and
		// reported success all the way to the driver's default database.
		String body = mvc().perform(post("/mcp")
						.header("Authorization", "Bearer " + TOKEN)
						.contentType(MediaType.APPLICATION_JSON)
						.accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM)
						.content("""
								{"jsonrpc":"2.0","id":1,"method":"initialize","params":{
								  "protocolVersion":"2024-11-05",
								  "capabilities":{},
								  "clientInfo":{"name":"probe","version":"1"}}}"""))
				.andReturn().getResponse().getContentAsString();

		assertThat(body).contains("scalable-portfolio-monitor");
	}
}
