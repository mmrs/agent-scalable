package capital.scalable.agent.console.config;

import java.time.Duration;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** The front end's scripts and styles: their names carry a hash of their content, so a browser keeps them. */
@Configuration(proxyBeanMethods = false)
public class ConsoleAppConfiguration implements WebMvcConfigurer {

	@Override
	public void addResourceHandlers(ResourceHandlerRegistry registry) {
		registry.addResourceHandler("/console/app/*.js", "/console/app/*.css")
				.addResourceLocations("classpath:/static/console/app/")
				.setCacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable());
	}
}
