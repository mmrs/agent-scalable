package capital.scalable.agent.console.controller;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import capital.scalable.agent.console.ConsoleRememberMeServices;
import capital.scalable.agent.console.service.EventStreamService;
import capital.scalable.agent.console.service.SignInService;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** The line an open page listens on for what the ingest has just stored. */
@Controller
public class EventsController {

	private final EventStreamService events;

	private final SignInService signIns;

	public EventsController(EventStreamService events, SignInService signIns) {
		this.events = events;
		this.signIns = signIns;
	}

	@GetMapping("/console/api/events")
	void listen(HttpServletRequest request, HttpServletResponse response, HttpSession session) throws IOException {
		Object series = session.getAttribute(ConsoleRememberMeServices.SERIES);
		this.events.open(request, response, () -> series instanceof String live && this.signIns.isLive(live));
	}
}
