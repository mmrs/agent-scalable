package capital.scalable.agent.console.controller;

import java.util.Objects;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

import capital.scalable.agent.console.service.LoginCodeDeliveryService;

/**
 * The sign-in pages. Spring Security handles what they post; these only render them.
 */
@Controller
public class LoginController {

	private final LoginCodeDeliveryService delivery;

	public LoginController(LoginCodeDeliveryService delivery) {
		this.delivery = delivery;
	}

	/** Email is offered only once a sender is configured; until then the code goes to Telegram. */
	@GetMapping("/console/login")
	String login(Authentication user, Model model) {
		if (signedIn(user)) {
			return SIGNED_IN;
		}
		model.addAttribute("emailEnabled", this.delivery.emailConfigured());
		return "console/login";
	}

	@GetMapping("/console/login/code")
	String code(Authentication user) {
		return signedIn(user) ? SIGNED_IN : "console/code";
	}

	/** A signed-in visitor has nothing to do on a sign-in page, however it got there. */
	private static final String SIGNED_IN = "redirect:/console/reports";

	private static boolean signedIn(Authentication user) {
		return Objects.nonNull(user) && user.isAuthenticated()
				&& !(user instanceof AnonymousAuthenticationToken);
	}
}
