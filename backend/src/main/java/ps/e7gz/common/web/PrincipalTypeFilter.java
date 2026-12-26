package ps.e7gz.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import ps.e7gz.common.security.AuthenticatedSubject;

/** Right after the security chain: notes who calls, for {@link RequestLogFilter}, which runs outside the chain. */
@Component
@Order(SecurityProperties.DEFAULT_FILTER_ORDER + 1)
public class PrincipalTypeFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        request.setAttribute(RequestLogFilter.PRINCIPAL_TYPE,
                authentication != null && authentication.getPrincipal() instanceof AuthenticatedSubject subject
                        ? subject.type().name() : "ANONYMOUS");
        chain.doFilter(request, response);
    }
}
