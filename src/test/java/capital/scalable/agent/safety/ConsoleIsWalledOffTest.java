package capital.scalable.agent.safety;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import capital.scalable.agent.chat.service.AnswerBackendService;
import capital.scalable.agent.chat.service.ChatPollerService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.console.config.ConsoleSettingsConfiguration;
import capital.scalable.agent.console.service.ConsoleSignInService;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The console answers the internet; nothing it runs may reach the broker or an MCP tool, and every
 * page it serves is a named decision.
 *
 * <p>One exception, which rule 2 names: the Session page starts the read-only sign-in /login
 * starts, behind a Telegram code, through {@link ConsoleSignInService} and its start() alone.
 */
class ConsoleIsWalledOffTest {

	private static final JavaClasses PRODUCTION = new ClassFileImporter()
			.withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
			.importPackages("capital.scalable.agent");

	/** Every page and form the console serves; a new one is added here, deliberately. */
	private static final Set<String> CONSOLE_ENDPOINTS = Set.of(
			"GET /",
			"GET /console",
			"GET /console/reports",
			"GET /console/reports/{page}",
			"GET /console/briefs",
			"GET /console/research",
			"GET /console/research/{kind}",
			"GET /console/research/{kind}/latest/content",
			"GET /console/research/{kind}/{day}",
			"GET /console/research/{kind}/{day}/content",
			"GET /console/reports/pnl/content",
			"GET /console/reports/volume/content",
			"GET /console/reports/cash-flow/content",
			"GET /console/reports/projection/content",
			"GET /console/reports/earnings-reaction/content",
			"GET /console/reports/alerts/content",
			"GET /console/login",
			"GET /console/login/code",
			"GET /console/activity",
			"GET /console/health",
			"GET /console/jobs",
			"GET /console/profile",
			"POST /console/profile/end",
			"POST /console/profile/end-all",
			"GET /console/settings",
			"GET /console/transactions",
			"GET /console/calendar",
			"POST /console/calendar/reminder",
			"POST /console/calendar/reminder/stop",
			"GET /console/holdings",
			"GET /console/app",
			"GET /console/app/{page:[\\w-]+}",
			"GET /console/app/{page:[\\w-]+}/{item:[\\w-]+}",
			"GET /console/app/{page:[\\w-]+}/{item:[\\w-]+}/{day:[\\w-]+}",
			"GET /console/api/reports",
			"GET /console/api/reports/{page}",
			"GET /console/api/me",
			"GET /console/api/events",
			"GET /console/api/calendar",
			"GET /console/api/session",
			"GET /console/api/profile",
			"GET /console/api/settings",
			"GET /console/api/activity",
			"GET /console/api/health",
			"GET /console/api/jobs",
			"GET /console/api/transactions",
			"GET /console/api/research/{kind}",
			"GET /console/api/research/{kind}/{day}",
			"GET /console/api/holdings",
			"GET /console/api/holdings/{isin}",
			"GET /console/api/holdings/{isin}/ticks",
			"GET /console/holdings/logo",
			"POST /console/settings/propose",
			"POST /console/settings/reset",
			"POST /console/settings/confirm",
			"POST /console/settings/cancel",
			"POST /console/settings/chat-provider",
			"POST /console/settings/chat-provider/confirm",
			"POST /console/settings/chat-provider/cancel",
			"POST /console/settings/restart",
			"POST /console/settings/restart/confirm",
			"POST /console/settings/restart/cancel",
			"GET /console/session",
			"POST /console/session/sign-in",
			"POST /console/session/sign-in/confirm",
			"POST /console/session/sign-in/cancel",
			"GET /console/sw.js",
			"GET /console/manifest.webmanifest",
			"GET /console/icon-180.png",
			"GET /console/icon-192.png",
			"GET /console/icon-512.png",
			"POST /console/push/subscribe",
			"POST /console/push/unsubscribe",
			"POST /console/push/remove",
			"POST /console/push/test",
			"POST /console/push/pause",
			"POST /console/push/kinds");

	@Test
	@DisplayName("console code depends on nothing in broker and on no MCP tool class")
	void consoleCannotReachTheBroker() {
		noClasses().that().resideInAPackage("..agent.console..")
				.should().dependOnClassesThat().resideInAnyPackage("..agent.broker..", "..agent.mcp..")
				.because("the console is internet-facing and must never cause a broker call")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("the console reaches the read-only sign-in through one class, and its wiring")
	void signInHasOneDoor() {
		noClasses().that().resideInAPackage("..agent.console..")
				.and().doNotBelongToAnyOf(ConsoleSignInService.class, ConsoleSettingsConfiguration.class)
				.should().dependOnClassesThat().belongToAnyOf(ChatSignInService.class)
				.because("the Session page's sign-in is the console's one way to the broker, behind its "
						+ "Telegram code; any other page reaching it would be a second door")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("that class only starts the sign-in, the same one /login starts")
	void signInOnlyStarts() {
		noClasses().that().belongToAnyOf(ConsoleSignInService.class)
				.should().callMethodWhere(DescribedPredicate.describe("a ChatSignInService method other than start()",
						call -> call.getTargetOwner().isEquivalentTo(ChatSignInService.class)
								&& !call.getName().equals("start")))
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("the console switches who answers in chat, and can never speak to the chat")
	void chatIsNotAskedFromTheConsole() {
		noClasses().that().resideInAPackage("..agent.console..")
				.should().dependOnClassesThat().belongToAnyOf(ChatPollerService.class, AnswerBackendService.class,
						ChatProviderRegistryService.class)
				.because("the poller takes a question or a /login; the console gets the narrow switch alone")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("what the console lists and checks is read here, never asked of the broker")
	void transactionsAreStoreOnly() {
		noClasses().that().resideInAnyPackage("..agent.transactions..", "..agent.health..", "..agent.jobs..",
				"..agent.push..", "..agent.holdings..")
				.should().dependOnClassesThat().resideInAnyPackage("..agent.broker.client..",
						"..agent.broker.service..", "..agent.mcp..", "..agent.chat..", "..agent.schedule..")
				.because("the console reads transactions, jobs and health, and keeps browser subscriptions, "
						+ "through these packages, so "
						+ "they must not reach the broker, a tool, or a scheduler that does")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("the console and the store readers may read what ingest stored, never run an ingest")
	void noIngestIsStartedFromTheConsole() {
		noClasses().that().resideInAnyPackage("..agent.console..", "..agent.transactions..",
				"..agent.health..", "..agent.jobs..", "..agent.push..", "..agent.holdings..")
				.should().dependOnClassesThat().resideInAPackage("..agent.ingest.service..")
				.because("an ingest reads the broker; what the console shows of it is the stored state, "
						+ "and a control that started one would be a second door to the broker")
				.check(PRODUCTION);
	}

	@Test
	@DisplayName("every controller lives in the console package")
	void controllersAreConsoleOnly() {
		List<String> elsewhere = PRODUCTION.stream()
				.filter(type -> type.isAnnotatedWith(Controller.class)
						|| type.isAnnotatedWith(RestController.class))
				.map(type -> type.getName())
				.filter(name -> !name.startsWith("capital.scalable.agent.console."))
				.toList();

		assertThat(elsewhere).as("a controller outside console/ would be a new HTTP surface").isEmpty();
	}

	@Test
	@DisplayName("the console serves exactly the pages named here")
	void endpointsAreNamed() throws ClassNotFoundException {
		Set<String> served = new TreeSet<>();
		for (var type : PRODUCTION) {
			if (!type.isAnnotatedWith(Controller.class) && !type.isAnnotatedWith(RestController.class)) {
				continue;
			}
			for (Method method : Class.forName(type.getName()).getDeclaredMethods()) {
				served.addAll(mappings(method));
			}
		}

		assertThat(served).as("the scan found the console's controllers").isNotEmpty();
		assertThat(served).containsExactlyInAnyOrderElementsOf(CONSOLE_ENDPOINTS);
	}

	private static List<String> mappings(Method method) {
		List<String> found = new ArrayList<>();
		GetMapping get = method.getAnnotation(GetMapping.class);
		if (get != null) {
			for (String path : get.value()) {
				found.add("GET " + path);
			}
		}
		PostMapping post = method.getAnnotation(PostMapping.class);
		if (post != null) {
			for (String path : post.value()) {
				found.add("POST " + path);
			}
		}
		RequestMapping any = method.getAnnotation(RequestMapping.class);
		if (any != null) {
			for (String path : any.value()) {
				found.add("ANY " + path);
			}
		}
		return found;
	}
}
