package capital.scalable.agent.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("the production log folder is bounded as a whole, not only per file and per age")
class LogCapTest {

	@Test
	@DisplayName("a total size cap is set beside the history and the file size")
	void totalCapIsSet() {
		YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
		yaml.setResources(new ClassPathResource("application-prod.yaml"));
		var properties = yaml.getObject();

		assertThat(properties).isNotNull();
		assertThat(properties.getProperty("logging.logback.rollingpolicy.total-size-cap")).isEqualTo("2GB");
		assertThat(properties.getProperty("logging.logback.rollingpolicy.max-history")).isNotBlank();
	}
}
