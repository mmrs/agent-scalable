package capital.scalable.agent.console.controller;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.Arrays;
import java.util.Objects;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriUtils;

import capital.scalable.agent.console.ConsolePaths;

/**
 * The Angular front end ({@code frontend/}), built into the jar by {@code bin/deploy.sh}: one page for
 * every address under {@code /console/app}, and who is signed in. Its data is {@code /console/api}.
 */
@Controller
public class AppController {

	private static final String BASE = "<base href=\"/console/app/\">";

	/** Who is signed in, and what a form of the app must post back. */
	public record Me(String email, String csrfName, String csrf) {
	}

	private final Resource index;

	public AppController(@Value("classpath:/static/console/app/index.html") Resource index) {
		this.index = index;
	}

	/** No dot in the names, so a script or stylesheet is never answered with the page. */
	@GetMapping({ "/console/app", "/console/app/{page:[\\w-]+}", "/console/app/{page:[\\w-]+}/{item:[\\w-]+}",
			"/console/app/{page:[\\w-]+}/{item:[\\w-]+}/{day:[\\w-]+}" })
	ResponseEntity<String> app(HttpServletRequest request) throws IOException {
		if (!this.index.exists()) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "the front end is not built into this run");
		}
		String page = this.index.getContentAsString(StandardCharsets.UTF_8);
		return ResponseEntity.ok().contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
				.cacheControl(CacheControl.noStore())
				.body(page.replace(BASE, "<base href=\"" + ConsolePaths.to(request, "/console/app/") + "\">"));
	}

	/** Where a page's earlier address leads: the same page in the app, whatever it was asked with. */
	static String moved(HttpServletRequest request, String... segments) {
		String place = Arrays.stream(segments).map(each -> UriUtils.encodePathSegment(each, StandardCharsets.UTF_8))
				.collect(Collectors.joining("/"));
		return "redirect:/console/app/" + place
				+ (Objects.isNull(request.getQueryString()) ? "" : "?" + request.getQueryString());
	}

	@GetMapping("/console/api/me")
	@ResponseBody
	Me me(Principal user, CsrfToken csrf) {
		return new Me(user.getName(), csrf.getParameterName(), csrf.getToken());
	}
}
