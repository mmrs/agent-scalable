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
import capital.scalable.agent.console.ConsoleTimingFilter;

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
			// A phone on a mobile network waits on the bytes: the settings page is 318 KB as sent
			// and 38 KB gzipped. The console's port only; MCP's streams and keeps its own.
			connector.setProperty("compression", "on");
			connector.setProperty("compressionMinSize", "1024");
			connector.setProperty("compressibleMimeType",
					"text/html,text/css,text/javascript,application/javascript,application/json,application/manifest+json");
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

	/** Right after it, so the time logged covers security and the page alike. */
	@Bean
	FilterRegistrationBean<ConsoleTimingFilter> consoleTiming(ConsoleProperties properties) {
		FilterRegistrationBean<ConsoleTimingFilter> registration = new FilterRegistrationBean<>(
				new ConsoleTimingFilter(properties.port()));
		registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 1);
		return registration;
	}
}
