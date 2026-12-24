package com.example.EasyApply.Config;

import com.example.EasyApply.admin.AdminAccess;
import com.example.EasyApply.auth.GoogleAuthorizationRequestResolver;
import com.example.EasyApply.auth.OAuthLoginFailureHandler;
import com.example.EasyApply.auth.OAuthLoginSuccessHandler;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.JsonErrorWriter;
import com.example.EasyApply.common.RequireAjaxHeaderFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.logout.HttpStatusReturningLogoutSuccessHandler;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Deny-by-default API security.
 *
 * <ul>
 *   <li>Sign-in: Google OAuth (offline access, so campaigns can send in the background).</li>
 *   <li>Sessions: Spring Session JDBC cookie ({@code SESSION}); the API answers JSON 401 instead of redirecting.</li>
 *   <li>Admin area: only accounts listed in {@code easyapply.admin.emails}, checked on every request.</li>
 *   <li>CSRF: state-changing requests must carry {@code X-Requested-With: XMLHttpRequest} (which a cross-site form
 *       or a non-allowed origin cannot send) and, when present, an allowed {@code Origin}.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final String[] PUBLIC_ENDPOINTS = {
            "/",
            "/error",
            "/actuator/health",
            "/actuator/health/**",
            "/actuator/info",
            "/oauth2/**",
            "/login/**",
            "/easyapply/auth/me",
            "/easyapply/billing/config",
            "/easyapply/billing/webhook"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            ClientRegistrationRepository clientRegistrationRepository,
            CorsConfigurationSource corsConfigurationSource,
            OAuthLoginSuccessHandler successHandler,
            OAuthLoginFailureHandler failureHandler,
            AdminAccess adminAccess
    ) throws Exception {
        http
                // Replaced by RequireAjaxHeaderFilter: works with a cross-site SPA without a token round-trip.
                .csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(PUBLIC_ENDPOINTS).permitAll()
                        .requestMatchers("/easyapply/admin/**").access((authentication, context) ->
                                new AuthorizationDecision(adminAccess.isAdmin(authentication.get())))
                        .anyRequest().authenticated()
                )
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((request, response, authException) ->
                                JsonErrorWriter.write(response, HttpStatus.UNAUTHORIZED, ErrorCodes.UNAUTHENTICATED,
                                        "Sign in with Google to continue."))
                        .accessDeniedHandler((request, response, accessDeniedException) ->
                                JsonErrorWriter.write(response, HttpStatus.FORBIDDEN, ErrorCodes.FORBIDDEN,
                                        "You don't have access to this resource."))
                )
                .oauth2Login(oauth2 -> oauth2
                        // Disables Spring's generated login page; sign-in always starts at Google.
                        .loginPage("/oauth2/authorization/google")
                        .authorizationEndpoint(endpoint -> endpoint
                                .authorizationRequestResolver(new GoogleAuthorizationRequestResolver(clientRegistrationRepository)))
                        .successHandler(successHandler)
                        .failureHandler(failureHandler)
                )
                .logout(logout -> logout
                        .logoutRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/logout"))
                        .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler(HttpStatus.NO_CONTENT))
                        .invalidateHttpSession(true)
                        .clearAuthentication(true)
                )
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'; base-uri 'none'"))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .frameOptions(frame -> frame.deny())
                )
                .addFilterBefore(new RequireAjaxHeaderFilter(corsConfigurationSource), LogoutFilter.class);
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${easyapply.cors.allowed-origins:}") String allowedOrigins,
            @Value("${easyapply.frontend-url:http://localhost:4200}") String frontendUrl
    ) {
        List<String> patterns = new ArrayList<>();
        Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(s -> s.replaceAll("/+$", ""))
                .forEach(patterns::add);
        String frontendOrigin = originOf(frontendUrl);
        if (frontendOrigin != null && !patterns.contains(frontendOrigin)) {
            patterns.add(frontendOrigin);
        }

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(patterns);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Content-Type", "Accept", "Accept-Language", RequireAjaxHeaderFilter.HEADER));
        config.setExposedHeaders(List.of("Content-Disposition", "Retry-After"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    static String originOf(String url) {
        try {
            URI uri = URI.create(url.trim());
            if (uri.getScheme() == null || uri.getHost() == null) {
                return null;
            }
            return uri.getScheme() + "://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "");
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
