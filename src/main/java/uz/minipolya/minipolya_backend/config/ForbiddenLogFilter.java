package uz.minipolya.minipolya_backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * One log line for every 403, whoever answered it: a role check in {@link SecurityConfig},
 * a blocked account in {@link JwtAuthFilter}, or a service's ownership check through
 * {@code GlobalExceptionHandler}. It records the method, the path (never the query string)
 * and the user id — never a header, a token or a body.
 *
 * <p>Registered inside the security chain just before {@link JwtAuthFilter} (not as a bean,
 * so the servlet container does not run it a second time). The user id comes from the
 * request attribute {@link #USER_ID} that {@code JwtAuthFilter} sets as soon as it has read
 * a valid token, so a blocked user — who never gets an authentication — is named too.
 */
@Slf4j
public class ForbiddenLogFilter extends OncePerRequestFilter {

    /** Request attribute holding the caller's user id once a valid token has been read. */
    public static final String USER_ID = ForbiddenLogFilter.class.getName() + ".userId";

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);
        } finally {
            if (response.getStatus() == HttpStatus.FORBIDDEN.value()) {
                log.warn("403 Forbidden: {} {} userId={}",
                        request.getMethod(), request.getRequestURI(), userId(request));
            }
        }
    }

    private static Object userId(HttpServletRequest request) {
        Object fromToken = request.getAttribute(USER_ID);
        if (fromToken != null) {
            return fromToken;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof UUID id ? id : "anonymous";
    }
}
