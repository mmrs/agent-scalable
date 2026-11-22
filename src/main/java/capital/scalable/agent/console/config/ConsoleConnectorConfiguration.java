package capital.scalable.agent.console.config;

import org.apache.catalina.connector.Connector;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.tomcat.TomcatWebServerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import capital.scalable.agent.config.ConsoleProperties;
import capital.scalable.agent.console.ConsolePaths;
import capital.scalable.agent.console.ConsolePrefixFilter;

/**
 * The console's port: a second connector on the same Tomcat, so MCP and the console share one
 * JVM but never a port. Which paths each port answers is decided in {@code SecurityConfiguration}.
 */
@Configuration
public class ConsoleConnectorConfiguration {

	@Bean
	WebServerFactoryCustomizer<TomcatServletWebServerFactory> consoleConnector(
			ConsoleProperties properties) {
		return factory -> {
			Connector connector = new Connector(TomcatWebServerFactory.DEFAULT_PROTOCOL);
			connector.setPort(properties.port());
			connector.setProperty("address", properties.address());
			factory.addAdditionalConnectors(connector);
		};
	}

	/** First of all filters, so security and every link see the console under its published name. */
	@Bean
	FilterRegistrationBean<ConsolePrefixFilter> consolePrefix(ConsoleProperties properties,
			@Value("${spring.application.name:}") String name) {
		FilterRegistrationBean<ConsolePrefixFilter> registration = new FilterRegistrationBean<>(
				new ConsolePrefixFilter(properties.port(), ConsolePaths.prefixFor(name)));
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
		return registration;
	}
}
