package capital.scalable.agent;

import io.mongock.runner.springboot.EnableMongock;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * MCP server for the Scalable portfolio monitor.
 *
 * <p>The agent suggests; it never acts. No operation that places, modifies or cancels an order
 * exists anywhere in this application, and none that establishes a broker session. That is
 * enforced by absence rather than by checks — see {@code safety-perimeter} in the specs.
 */
@EnableMongock
@SpringBootApplication
@ConfigurationPropertiesScan
public class AgentServerApplication {

	public static void main(String[] args) {
		SpringApplication.run(AgentServerApplication.class, args);
	}
}
