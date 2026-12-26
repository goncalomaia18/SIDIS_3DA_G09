package pt.isep.sidis.aircraftmaintenance.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;

@Component
public class MtlsAuditFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(MtlsAuditFilter.class);

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String clientIdentity = extractClientIdentity(request);
        String prevClient = MDC.get("mtlsClient");
        if (clientIdentity != null) {
            MDC.put("mtlsClient", clientIdentity);
        }

        try {
            filterChain.doFilter(request, response);
        } finally {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            String principal = (auth != null && auth.isAuthenticated()) ? auth.getName() : "anonymous";
            if (!request.getRequestURI().startsWith("/actuator/")) {
                log.info("HTTP access method={} path={} status={} principal={} mtlsClient={}",
                        request.getMethod(),
                        request.getRequestURI(),
                        response.getStatus(),
                        principal,
                        clientIdentity != null ? clientIdentity : "none");
            }
            if (prevClient == null) {
                MDC.remove("mtlsClient");
            } else {
                MDC.put("mtlsClient", prevClient);
            }
        }
    }

    private String extractClientIdentity(HttpServletRequest request) {
        Object attr = request.getAttribute("jakarta.servlet.request.X509Certificate");
        if (!(attr instanceof X509Certificate[] certs) || certs.length == 0) {
            return null;
        }
        X509Certificate leaf = certs[0];
        try {
            Collection<List<?>> sans = leaf.getSubjectAlternativeNames();
            if (sans != null) {
                for (List<?> san : sans) {
                    if (san.size() >= 2 && san.get(1) != null) {
                        int type = (Integer) san.get(0);
                        // 6 = URI (SPIFFE ID), 2 = DNS
                        if (type == 6 || type == 2) {
                            return san.get(1).toString();
                        }
                    }
                }
            }
        } catch (CertificateParsingException ignored) {
            // fallback para Subject DN
        }
        return leaf.getSubjectX500Principal().getName();
    }
}