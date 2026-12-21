package com.system.hms.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * Serves the single-page app from the same origin as the API.
 *
 * <p>Deep links such as /residents/{id} only exist in the browser's router, so
 * they must be handed to index.html instead of 404ing. Real API mappings are
 * more specific and still win; an unmatched /api path is explicitly 404 so a
 * wrong endpoint never answers with an HTML page.
 */
@Controller
public class SpaForwardingController {

    @GetMapping({"/{a:[^\\.]*}", "/{a:[^\\.]*}/{b:[^\\.]*}", "/{a:[^\\.]*}/{b:[^\\.]*}/{c:[^\\.]*}"})
    public String forwardToIndex(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.startsWith("/api/") || path.startsWith("/actuator/")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return "forward:/index.html";
    }
}
