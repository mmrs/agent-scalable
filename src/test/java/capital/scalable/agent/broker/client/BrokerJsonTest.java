package capital.scalable.agent.broker.client;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The one reader of broker values: a figure written either way, and nothing where there is none. */
class BrokerJsonTest {

	private static JsonNode json(String text) {
		return new ObjectMapper().readTree(text);
	}

	@Test
	@DisplayName("a number reads the same whether the broker wrote it as a number or a string")
	void readsEitherSpelling() {
		assertThat(BrokerJson.decimal(json("{\"a\": 1.25}"), "a")).isEqualByComparingTo("1.25");
		assertThat(BrokerJson.decimal(json("{\"a\": \"1.25\"}"), "a")).isEqualByComparingTo("1.25");
	}

	@Test
	@DisplayName("a figure that is absent, null, a word or a block is null, never zero")
	void absentIsNull() {
		JsonNode record = json("{\"nothing\": null, \"word\": \"n/a\", \"block\": {\"b\": 1}}");

		assertThat(BrokerJson.decimal(record, "missing")).isNull();
		assertThat(BrokerJson.decimal(record, "nothing")).isNull();
		assertThat(BrokerJson.decimal(record, "word")).isNull();
		assertThat(BrokerJson.decimal(record, "block")).isNull();
		assertThat(BrokerJson.decimal(null, "a")).isNull();
		assertThat(BrokerJson.decimal(record.path("missing"), "a")).isNull();
	}

	@Test
	@DisplayName("the first path that holds a value wins, and a dotted path reads inside a block")
	void firstPathWins() {
		JsonNode record = json("{\"name\": null, \"instrument\": {\"name\": \"Apple\"}}");

		assertThat(BrokerJson.text(record, "name", "instrument.name")).isEqualTo("Apple");
		assertThat(BrokerJson.textOr(record, new String[] { "ticker" }, "?")).isEqualTo("?");
	}
}
