package capital.scalable.agent.console.controller;

import java.security.Principal;
import java.util.Objects;

import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/** What every console page's bar and drawer show: who is signed in. */
@ControllerAdvice(basePackageClasses = ConsoleModelAdvice.class)
public class ConsoleModelAdvice {

	/** The signed-in address, or null on the sign-in pages. */
	@ModelAttribute("signedInAs")
	String signedInAs(Principal user) {
		return Objects.isNull(user) ? null : user.getName();
	}
}
