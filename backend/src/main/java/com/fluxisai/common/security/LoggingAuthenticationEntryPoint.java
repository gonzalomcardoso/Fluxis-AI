package com.fluxisai.common.security;

import java.io.IOException;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * Answers unauthenticated API requests with 401, and logs the Gmail OAuth callback case.
 *
 * <p>The callback is under {@code /api/**}, so a request without a valid session is
 * rejected here, before the controller can log a reason. Only booleans are logged:
 * never the cookie, the query string, the code, the state or the error description.</p>
 */
class LoggingAuthenticationEntryPoint implements AuthenticationEntryPoint {

    static final String GMAIL_OAUTH_CALLBACK_PATH = "/api/gmail/oauth/callback";

    private static final Logger LOGGER = LoggerFactory.getLogger(LoggingAuthenticationEntryPoint.class);

    private final AuthenticationEntryPoint delegate = new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED);

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException) throws IOException, ServletException {
        if (GMAIL_OAUTH_CALLBACK_PATH.equals(pathWithinApplication(request))) {
            LOGGER.warn(
                    "Gmail OAuth callback rejected: status=401 reason=unauthenticated "
                            + "hasSessionCookie={} hasCode={} hasState={} hasError={}",
                    request.getRequestedSessionId() != null,
                    request.getParameter("code") != null,
                    request.getParameter("state") != null,
                    request.getParameter("error") != null);
        }
        delegate.commence(request, response, authException);
    }

    private static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (uri == null) {
            return "";
        }
        return contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)
                ? uri.substring(contextPath.length())
                : uri;
    }
}
