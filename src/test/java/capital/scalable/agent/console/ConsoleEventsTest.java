package capital.scalable.agent.console;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;

import capital.scalable.agent.ingest.model.DataStored;
import capital.scalable.agent.ingest.model.IngestDataset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@DisplayName("an open page is told what was just stored, by name alone, for as long as it is signed in")
class ConsoleEventsTest extends ConsoleIT {

	@Autowired
	private ApplicationEventPublisher events;

	private HttpResponse<InputStream> listen() throws Exception {
		return this.browser.client().send(HttpRequest.newBuilder(
				URI.create("http://127.0.0.1:" + CONSOLE_PORT + "/console/api/events")).build(),
				HttpResponse.BodyHandlers.ofInputStream());
	}

	/** The next event's name, or null once the line has ended. */
	private static String next(BufferedReader line) {
		return assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
			try {
				for (String text = line.readLine(); text != null; text = line.readLine()) {
					if (text.startsWith("event: ")) {
						return text.substring(7);
					}
					assertThat(text).as("a name and nothing else").matches("(data: [a-z]+)?");
				}
			}
			catch (IOException ex) {
				return null;
			}
			return null;
		});
	}

	@Test
	@DisplayName("a stored dataset reaches the page at once, and signing out ends the line")
	void tellsAndEnds() throws Exception {
		signIn();
		HttpResponse<InputStream> answer = listen();
		assertThat(answer.statusCode()).isEqualTo(200);
		assertThat(answer.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("text/event-stream"));
		try (BufferedReader line = new BufferedReader(new InputStreamReader(answer.body(), StandardCharsets.UTF_8))) {
			assertThat(next(line)).isEqualTo("hello");
			this.events.publishEvent(new DataStored(IngestDataset.SNAPSHOT));
			assertThat(next(line)).isEqualTo("snapshot");

			String csrf = csrf("/console/api/me");
			form(CONSOLE_PORT, "/console/logout", Map.of("_csrf", csrf));
			this.events.publishEvent(new DataStored(IngestDataset.TRANSACTIONS));
			assertThat(next(line)).as("nothing after the sign-out").isNull();
		}
	}

	@Test
	@DisplayName("a visitor who is not signed in gets no line")
	void needsSignIn() throws Exception {
		assertThat(listen().statusCode()).isEqualTo(302);
	}
}
