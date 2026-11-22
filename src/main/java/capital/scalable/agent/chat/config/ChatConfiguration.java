package capital.scalable.agent.chat.config;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import lombok.extern.slf4j.Slf4j;

import capital.scalable.agent.activity.entity.ActivityEventEntity;
import capital.scalable.agent.activity.service.ActivityService;
import capital.scalable.agent.broker.client.ScClient;
import capital.scalable.agent.broker.model.SessionMode;
import capital.scalable.agent.broker.service.SessionFileModeService;
import capital.scalable.agent.broker.service.SessionModeDetectorService;
import capital.scalable.agent.chat.client.TelegramClient;
import capital.scalable.agent.chat.repository.ChatAuditDocumentRepository;
import capital.scalable.agent.chat.repository.ChatAuditRepository;
import capital.scalable.agent.chat.repository.ChatConversationRepository;
import capital.scalable.agent.chat.repository.ChatOffsetRepository;
import capital.scalable.agent.chat.repository.ChatProviderRepository;
import capital.scalable.agent.chat.repository.DiscardingChatAuditRepository;
import capital.scalable.agent.chat.repository.MongoChatAuditRepository;
import capital.scalable.agent.chat.service.AlertDeliveryService;
import capital.scalable.agent.chat.service.AntigravityBackendService;
import capital.scalable.agent.chat.service.ChatAuditService;
import capital.scalable.agent.chat.service.ChatAuthorisationService;
import capital.scalable.agent.chat.service.ChatPollerService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService;
import capital.scalable.agent.chat.service.ChatProviderRegistryService.Provider;
import capital.scalable.agent.chat.service.ChatSignInService;
import capital.scalable.agent.chat.service.ChildEnvironmentService;
import capital.scalable.agent.chat.service.ChildRootService;
import capital.scalable.agent.chat.service.ClaudeBackendService;
import capital.scalable.agent.chat.service.McpRegistrationService;
import capital.scalable.agent.chat.service.PlaybookService;
import capital.scalable.agent.chat.service.PollerSupervisorService;
import capital.scalable.agent.chat.service.ReplyExpiryService;
import capital.scalable.agent.config.ChatProperties;
import capital.scalable.agent.config.ChatProperties.ProviderProperties;
import capital.scalable.agent.config.FixtureRun;
import capital.scalable.agent.schedule.service.SessionExpiryScheduleService;
import capital.scalable.agent.schedule.service.SessionExpiryService;
import capital.scalable.agent.usage.service.UsageRecorderService;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the inbound chat bridge and runs it.
 *
 * <p>A thread in the server, where the previous system ran a separate process with its own pidfile.
 * That removes the failure where the monitor runs and the bot silently does not, and introduces one
 * where a dying thread takes the bridge with it — which {@link PollerSupervisorService} answers for.
 *
 * <p>The bridge starts only when it can actually work. An absent token or chat id is not an error
 * — it is the normal state on a machine that is not the one that owns alert delivery, and starting
 * a poller there would take the token away from the machine that is.
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class ChatConfiguration {

	/**
	 * The repository's own hook, owned by neither CLI — the same shape as {@code playbooks/}.
	 *
	 * <p>Claude Code reaches it through {@code .claude/settings.json}; the antigravity child's
	 * port imports its matching. It sits outside {@code .claude/} because it is no longer one
	 * CLI's file.
	 */
	static final Path SHARED_HOOK = Path.of("hooks", "block-trading.py");

	/**
	 * Chat's registrations, one per CLI, each declaring every server a chat child is given.
	 *
	 * <p>The project's own {@code .mcp.json} is deliberately not among them: it belongs to the
	 * user's interactive sessions, and no chat child reads it.
	 */
	static final Path CLAUDE_REGISTRATION = Path.of("mcp", "chat", "claude.json");

	/**
	 * The skill links this CLI is pointed at, beside Claude Code's own {@code .claude/skills}.
	 * Both trees link the same playbooks, and both are in the repository rather than generated.
	 */
	static final Path AGY_SKILLS = Path.of(".agents", "skills");

	/**
	 * The same servers as {@code .mcp.json}, written in agy's own shape.
	 *
	 * <p>Duplicated rather than translated: the two files are kept in step by hand and by
	 * {@code McpRegistrationServiceTest}, which is the trade this makes.
	 */
	static final Path AGY_REGISTRATION = Path.of("mcp", "chat", "antigravity.json");

	/** The playbooks' one source, read from the configured directory on every use. */
	@Bean
	PlaybookService playbooks(ChatProperties properties) {
		return new PlaybookService(Path.of(properties.playbooks()));
	}

	/**
	 * Every configured provider, built but not started: a context that never runs the bridge
	 * need not have any CLI installed. Starting is the runner's, per provider.
	 *
	 * <p>Each gets a PATH naming one private directory of links to the executables it was
	 * configured with, and nothing else. The antigravity child also gets a home of its own.
	 */
	@Bean
	ChatProviderRegistryService chatProviders(ChatProperties properties,
			UsageRecorderService usage) {
		Path workingDirectory = Path.of("").toAbsolutePath();
		// The ${AGENT_TOKEN} placeholder the files carry expands from this server's own
		// environment — Claude Code does it for itself, agy is given the filled result.
		McpRegistrationService registration = new McpRegistrationService(
				properties.database().uri(), System.getenv());
		Map<String, Provider> providers = new LinkedHashMap<>();
		properties.providers().forEach((name, settings) -> providers.put(name, switch (settings.cli()) {
			case "claude" -> claude(name, settings, properties, workingDirectory, usage, registration);
			case "antigravity" -> antigravity(name, settings, properties, workingDirectory, usage,
					registration);
			default -> throw new IllegalStateException("agent.chat.providers." + name
					+ ".cli is \"" + settings.cli() + "\"; the adapters are \"claude\" and "
					+ "\"antigravity\"");
		}));
		return new ChatProviderRegistryService(properties.defaultProvider(), providers);
	}

	private static Provider claude(String name, ProviderProperties settings, ChatProperties bridge,
			Path workingDirectory, UsageRecorderService usage, McpRegistrationService registration) {
		ChildEnvironmentService environment = new ChildEnvironmentService(settings.command(),
				settings.executables(), registration.databaseEnvironment());
		return new Provider(name, settings.cli(), settings.model(),
				new ClaudeBackendService(settings, bridge, workingDirectory, usage, environment,
						List.of(CLAUDE_REGISTRATION)),
				environment::prepare);
	}

	private static Provider antigravity(String name, ProviderProperties settings,
			ChatProperties bridge, Path workingDirectory, UsageRecorderService usage,
			McpRegistrationService registration) {
		ChildRootService root = new ChildRootService(Path.of(System.getProperty("user.home")),
				SHARED_HOOK, AGY_SKILLS, registration, AGY_REGISTRATION, settings.permissions());
		// The child's home is its own and new each start, so npx would install every
		// stdio server from scratch on the first answer after a restart. Pointed at the
		// server's own cache, it finds the pinned package already built.
		Map<String, String> childEnvironment = new LinkedHashMap<>(registration.databaseEnvironment());
		childEnvironment.put("npm_config_cache",
				Path.of(System.getProperty("user.home"), ".npm").toString());
		ChildEnvironmentService environment = AntigravityBackendService.environmentFor(
				settings.command(), settings.executables(), root.root(), childEnvironment);
		// Its own empty directory, not the repository: this CLI is served everything through
		// MCP, so a workspace full of files is nothing but something to be tempted by.
		return new Provider(name, settings.cli(), settings.model(),
				new AntigravityBackendService(settings.command(), settings.model(),
						settings.extraArgs(), bridge.isRedacted(), bridge.answerTimeout(),
						root.workspace(), usage, environment),
				() -> {
					root.prepare();
					environment.prepare();
				});
	}

	/**
	 * Where the transcript goes: the collection, or a discard on a fixture run.
	 *
	 * <p>No disk fallback. One briefly existed, on an ephemeral filesystem that rescues a record
	 * from a database blip and loses it to the next restart. {@code ChatAuditService} catches
	 * instead: the record is lost, never the answer.
	 */
	@Bean
	ChatAuditRepository chatAuditRepository(ChatAuditDocumentRepository documents,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		if (FixtureRun.isFixtureRun(fixtures)) {
			return new DiscardingChatAuditRepository();
		}
		return new MongoChatAuditRepository(documents);
	}

	@Bean
	ChatAuditService chatAudit(ChatAuditRepository records, ChatProperties properties, Clock clock) {
		return new ChatAuditService(records, properties.isAudited(), properties.isRedacted(), clock);
	}

	@Bean
	ChatPollerService chatPoller(ChatProperties properties, TelegramClient telegram,
			ChatProviderRegistryService providers, ChatOffsetRepository offsets,
			ChatConversationRepository conversations, ChatProviderRepository selections,
			ChatAuditService audit, Clock clock, ObjectProvider<ScClient> client,
			ObjectProvider<SessionModeDetectorService> modes,
			ObjectProvider<ChatSignInService> signIn,
			@Value("${agent.broker.fixtures:}") String fixtures) {
		ChatPollerService poller = new ChatPollerService(properties, telegram,
				new ChatAuthorisationService(properties.id()),
				providers, offsets, conversations, selections, audit,
				new ReplyExpiryService(telegram, properties.expireRepliesAfter(), clock),
				() -> detect(client, modes), FixtureRun.isFixtureRun(fixtures), clock);
		// /login, wired only where every part of the sign-in exists.
		ChatSignInService readOnly = signIn.getIfAvailable();
		if (Objects.nonNull(readOnly)) {
			poller.signInWith(readOnly);
		}
		return poller;
	}

	/**
	 * The one read-only sign-in, shared by /login and the console's Session page; absent unless
	 * every part exists. The mode check after a sign-in reads the session file afresh rather than
	 * through the badge's cache, which could still hold the session this sign-in replaced.
	 */
	@Bean
	ChatSignInService readOnlySignIn(ObjectProvider<ScClient> client,
			ObjectProvider<SessionFileModeService> sessionFile,
			ObjectProvider<AlertDeliveryService> delivery,
			ObjectProvider<SessionExpiryService> expiry, Clock clock,
			ObjectProvider<SessionExpiryScheduleService> expirySchedule,
			ObjectProvider<ActivityService> activity,
			@Value("${agent.broker.sign-in.timeout}") Duration signInTimeout) {
		ScClient broker = client.getIfAvailable();
		SessionFileModeService reader = sessionFile.getIfAvailable();
		AlertDeliveryService alerts = delivery.getIfAvailable();
		SessionExpiryService ends = expiry.getIfAvailable();
		if (Objects.isNull(broker) || Objects.isNull(reader) || Objects.isNull(alerts)
				|| Objects.isNull(ends)) {
			return null;
		}
		ChatSignInService signIn = new ChatSignInService(broker, new SessionModeDetectorService(reader),
				alerts, ends, clock, signInTimeout);
		// The Session page shows how it ended, and it and the expiry reminder read the sighting:
		// both are taken at once rather than at the next tick.
		signIn.afterSignIn((end, message) -> {
			activity.ifAvailable(events -> events.record(ActivityEventEntity.Kind.BROKER_SIGN_IN_ENDED,
					message.replaceAll("<[^>]+>", ""), "agent"));
			if (!end.timedOut() && Objects.equals(end.exitCode(), 0)) {
				expirySchedule.ifAvailable(SessionExpiryScheduleService::tick);
			}
		});
		return signIn;
	}

	private static SessionMode detect(ObjectProvider<ScClient> client,
			ObjectProvider<SessionModeDetectorService> modes) {
		ScClient broker = client.getIfAvailable();
		SessionModeDetectorService detector = modes.getIfAvailable();
		if (Objects.isNull(broker) || Objects.isNull(detector)) {
			return SessionMode.UNKNOWN;
		}
		return detector.detect(broker).session();
	}

	/**
	 * The poller's supervisor, exposed so {@code background_status} can report on it.
	 *
	 * <p>Present whether or not the bridge runs — a caller asking whether the bot is working needs
	 * an answer in the case where it is not, and a missing bean is not one.
	 */
	@Bean
	PollerSupervisorService pollerSupervisor(ChatProperties properties) {
		return new PollerSupervisorService(properties.errorBackoff(),
				properties.maxErrorBackoff());
	}

	/**
	 * Runs the loop on its own thread.
	 *
	 * <p>A plain daemon thread rather than a scheduled task: {@code getUpdates} is a long poll that
	 * blocks for the whole window, so putting it on the shared scheduler would hold a pool thread
	 * the monitor also needs. Daemon, so shutdown is not held up by a poll waiting on Telegram.
	 *
	 * <p>The default provider must start, or the bridge does not: a bridge that starts cleanly
	 * and answers nothing is the failure nobody notices. Any other provider may fail to start —
	 * a missing sign-in, say — and is refused by name until it can.
	 */
	@Bean
	ApplicationRunner chatPollerRunner(ChatPollerService poller, PollerSupervisorService supervisor,
			ChatProviderRegistryService providers) {
		return args -> {
			if (!poller.isUsable()) {
				// The reason comes from the poller, which owns the condition. Kept here as a copy,
				// the two drifted apart the moment either grew a fourth check.
				log.info("Chat bridge off — {}.", poller.unusableReason());
				return;
			}
			// A dead default provider takes the bridge down, never the application. Thrown from
			// an ApplicationRunner this closed the whole context, so one missing executable on
			// the child's PATH stopped the monitor, the digest and the MCP server with it.
			boolean defaultReady = true;
			for (Map.Entry<String, String> provider : providers.status().entrySet()) {
				String name = provider.getKey();
				String reason = provider.getValue();
				if (reason.isEmpty()) {
					log.info("Chat provider {} ready.", name);
				}
				else if (name.equals(providers.defaultName())) {
					defaultReady = false;
					log.error("Chat bridge off — the default provider \"{}\" cannot start: {}. "
							+ "Everything else on this server is unaffected.", name, reason);
				}
				else {
					log.warn("Chat provider {} unavailable — {}.", name, reason);
				}
			}
			if (!defaultReady) {
				return;
			}
			Thread thread = new Thread(() -> loop(poller, supervisor), "chat-poller");
			thread.setDaemon(true);
			thread.start();
			Provider standard = providers.defaultProvider();
			log.info("Chat bridge up — provider={} model={} providers={}.", standard.name(),
					standard.model(), providers.names());
		};
	}

	private static void loop(ChatPollerService poller, PollerSupervisorService supervisor) {
		while (!Thread.currentThread().isInterrupted()) {
			try {
				if (!supervisor.runOnce(poller::runCycle)) {
					poller.reportPollFailure(supervisor.lastFailure());
					Thread.sleep(supervisor.backoff());
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

}
