package capital.scalable.agent.console;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import capital.scalable.agent.activity.entity.ActivityEventEntity.Kind;
import capital.scalable.agent.activity.repository.ActivityEventRepository;
import capital.scalable.agent.console.entity.SignInEntity;
import capital.scalable.agent.console.repository.SignInRepository;
import capital.scalable.agent.reports.service.ReportArchiveService;

import static org.assertj.core.api.Assertions.assertThat;

/** What a sign-in survives, and how it ends: on one device, on all, and on theft. */
class ConsoleSessionsTest extends ConsoleIT {

	@Autowired
	private ReportArchiveService archive;

	@Autowired
	private SignInRepository signIns;

	@Autowired
	private ActivityEventRepository activity;

	@BeforeEach
	void writeArchive() throws Exception {
		archiveRoot(this.archive.root());
	}

	@Test
	@DisplayName("losing the in-memory session, as a deploy does, keeps the user signed in")
	void survivesARestart() throws Exception {
		signIn();
		String before = this.browser.cookie(REMEMBER);
		assertThat(before).as("a remember-me cookie on sign-in").isNotNull();

		this.browser.forget(SESSION);

		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		assertThat(this.browser.cookie(REMEMBER)).as("the token rotates on use").isNotEqualTo(before);
	}

	@Test
	@DisplayName("the sign-in cookies are HttpOnly and SameSite=Lax")
	void cookieFlags() throws Exception {
		requestCode(USER, "email");
		HttpResponse<String> verified = enterCode(this.codes.getLast());
		List<String> setCookies = verified.headers().allValues("Set-Cookie");

		assertThat(setCookies).anySatisfy(cookie -> assertThat(cookie)
				.startsWith(REMEMBER + "=").contains("HttpOnly").contains("SameSite=Lax"));
	}

	@Test
	@DisplayName("the profile lists both devices and marks this one")
	void profileListsDevices() throws Exception {
		Browser phone = this.browser;
		signIn();
		this.browser = Browser.fresh();
		signIn();

		HttpResponse<String> profile = get(CONSOLE_PORT, "/console/profile", false);
		assertThat(profile.statusCode()).isEqualTo(200);
		assertThat(profile.body()).contains(USER).contains("This device");
		assertThat(this.signIns.findByUsernameOrderByStartedAtDesc(USER)).hasSize(2);
		assertThat(phone).isNotNull();
	}

	@Test
	@DisplayName("ending another device's sign-in signs that device out at once, and only it")
	void endOne() throws Exception {
		Browser phone = this.browser;
		signIn();
		this.browser = Browser.fresh();
		Browser laptop = this.browser;
		signIn();
		String phoneSeries = this.signIns.findByUsernameOrderByStartedAtDesc(USER).stream()
				.map(SignInEntity::series)
				.filter(series -> !series.equals(seriesOf(laptop)))
				.findFirst().orElseThrow();

		String csrf = csrf("/console/profile");
		form(CONSOLE_PORT, "/console/profile/end", Map.of("series", phoneSeries, "_csrf", csrf));

		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		this.browser = phone;
		HttpResponse<String> ended = get(CONSOLE_PORT, "/console/report/", false);
		assertThat(ended.statusCode()).isEqualTo(302);
		assertThat(ended.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).contains("/console/login"));
	}

	@Test
	@DisplayName("signing out everywhere ends every device's session at its next request")
	void endAll() throws Exception {
		Browser phone = this.browser;
		signIn();
		this.browser = Browser.fresh();
		signIn();

		String csrf = csrf("/console/profile");
		form(CONSOLE_PORT, "/console/profile/end-all", Map.of("_csrf", csrf));

		for (Browser device : new Browser[] { phone, this.browser }) {
			this.browser = device;
			HttpResponse<String> response = get(CONSOLE_PORT, "/console/report/", false);
			assertThat(response.statusCode()).isEqualTo(302);
		}
		assertThat(this.signIns.findByUsernameOrderByStartedAtDesc(USER)).isEmpty();
	}

	@Test
	@DisplayName("signing out on one device leaves the other signed in")
	void signOutIsLocal() throws Exception {
		Browser phone = this.browser;
		signIn();
		this.browser = Browser.fresh();
		Browser laptop = this.browser;
		signIn();

		this.browser = phone;
		String csrf = csrf("/console/profile");
		HttpResponse<String> out = form(CONSOLE_PORT, "/console/logout", Map.of("_csrf", csrf));
		assertThat(out.headers().firstValue("Location")).hasValueSatisfying(
				location -> assertThat(location).endsWith("/console/login?signedout"));
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);

		this.browser = laptop;
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
	}

	@Test
	@DisplayName("a replayed token ends its own sign-in, owner included")
	void replayEndsEverything() throws Exception {
		signIn();
		Browser owner = this.browser;
		String stolen = owner.cookie(REMEMBER);

		// The owner's next restored session rotates the token past the stolen value.
		owner.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);

		this.browser = Browser.fresh();
		this.browser.plant(REMEMBER, stolen, CONSOLE_PORT);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);

		this.browser = owner;
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);
		assertThat(this.signIns.findByUsernameOrderByStartedAtDesc(USER)).isEmpty();
	}

	@Test
	@DisplayName("the token replaced last, as a browser that lost a renewal sends it, ends only that device")
	void lastReplacedEndsOneDevice() throws Exception {
		Browser phone = this.browser;
		signIn();
		String lost = phone.cookie(REMEMBER);
		phone.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		this.browser = Browser.fresh();
		Browser laptop = this.browser;
		signIn();

		this.browser = Browser.fresh();
		this.browser.plant(REMEMBER, lost, CONSOLE_PORT);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);

		this.browser = laptop;
		laptop.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		assertThat(this.signIns.findByUsernameOrderByStartedAtDesc(USER)).singleElement()
				.satisfies(signIn -> assertThat(signIn.series()).isEqualTo(seriesOf(laptop)));
	}

	@Test
	@DisplayName("a token older than the last replaced one is taken as theft and ends every sign-in")
	void olderReplayEndsEverything() throws Exception {
		Browser phone = this.browser;
		signIn();
		String stolen = phone.cookie(REMEMBER);
		phone.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		phone.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(200);
		this.browser = Browser.fresh();
		Browser laptop = this.browser;
		signIn();

		this.browser = Browser.fresh();
		this.browser.plant(REMEMBER, stolen, CONSOLE_PORT);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);

		this.browser = laptop;
		laptop.forget(SESSION);
		assertThat(get(CONSOLE_PORT, "/console/report/", false).statusCode()).isEqualTo(302);
		assertThat(this.signIns.findByUsernameOrderByStartedAtDesc(USER)).isEmpty();
	}

	private String seriesOf(Browser device) {
		String value = device.cookie(REMEMBER);
		String decoded = new String(java.util.Base64.getDecoder().decode(value));
		return java.net.URLDecoder.decode(decoded.split(":")[0], java.nio.charset.StandardCharsets.UTF_8);
	}

	@Test
	@DisplayName("signing in again in the same browser replaces its sign-in and names the device")
	void oneBrowserIsOneDevice() throws Exception {
		signIn();
		// The same browser, still carrying its remember-me cookie, signs in with a fresh code.
		String csrf = csrf("/console/settings");
		form(CONSOLE_PORT, "/console/login/send", Map.of("username", USER, "channel", "email", "_csrf", csrf));
		form(CONSOLE_PORT, "/console/login/verify", Map.of("token", this.codes.getLast(),
				"_csrf", csrf("/console/settings")));

		List<SignInEntity> live = this.signIns.findAll();
		assertThat(live).singleElement().satisfies(signIn -> assertThat(signIn.device()).isNotBlank());
	}

	@Test
	@DisplayName("a device is named by its system and browser")
	void devicesAreNamed() {
		assertThat(capital.scalable.agent.console.service.SignInService.deviceOf(
				"Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 "
						+ "(KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"))
				.isEqualTo("iPhone · Safari");
		assertThat(capital.scalable.agent.console.service.SignInService.deviceOf(
				"Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
						+ "Chrome/131.0 Safari/537.36"))
				.isEqualTo("Linux · Chrome");
		assertThat(capital.scalable.agent.console.service.SignInService.deviceOf(
				"Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36"))
				.isEqualTo("Android · Chrome");
		assertThat(capital.scalable.agent.console.service.SignInService.deviceOf(null))
				.isEqualTo("Unknown device");
	}

	@Test
	@DisplayName("signing in and out everywhere is in the Activity history, by device, and on its page")
	void signInsAreRecorded() throws Exception {
		this.activity.deleteAll();
		signIn();

		String csrf = csrf("/console/profile");
		String page = get(CONSOLE_PORT, "/console/activity?filter=sign-ins", false).body();
		form(CONSOLE_PORT, "/console/profile/end-all", Map.of("_csrf", csrf));

		assertThat(this.activity.findAll()).extracting(ActivityEventEntity::kind)
				.containsExactlyInAnyOrder(Kind.SIGNED_IN, Kind.SIGNED_OUT_EVERYWHERE);
		assertThat(this.activity.findAll()).extracting(ActivityEventEntity::summary)
				.noneMatch(summary -> summary.contains(USER));
		assertThat(page).contains("Signed in on");
	}
}
