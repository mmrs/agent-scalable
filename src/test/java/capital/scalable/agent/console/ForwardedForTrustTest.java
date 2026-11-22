package capital.scalable.agent.console;

import java.util.Properties;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("only this machine is trusted to say who a console visitor is")
class ForwardedForTrustTest {

	@Test
	@DisplayName("loopback forwards; a Tailscale or private address is a visitor, not a proxy")
	void onlyLoopbackIsAProxy() {
		YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
		yaml.setResources(new ClassPathResource("application.yaml"));
		Properties properties = yaml.getObject();
		Pattern proxies = Pattern.compile(properties.getProperty("server.tomcat.remoteip.internal-proxies"));

		assertThat(proxies.matcher("127.0.0.1").matches()).isTrue();
		assertThat(proxies.matcher("0:0:0:0:0:0:0:1").matches()).isTrue();
		assertThat(proxies.matcher("100.64.1.2").matches()).isFalse();
		assertThat(proxies.matcher("10.0.0.5").matches()).isFalse();
		assertThat(proxies.matcher("192.168.1.20").matches()).isFalse();
		assertThat(properties.getProperty("server.tomcat.remoteip.trusted-proxies")).isEmpty();
	}
}
