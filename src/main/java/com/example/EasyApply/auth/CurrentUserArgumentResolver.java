package com.example.EasyApply.auth;

import com.example.EasyApply.Services.UserAccountService;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.domain.AppUser;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

public class CurrentUserArgumentResolver implements HandlerMethodArgumentResolver {

    private final UserAccountService userAccountService;

    public CurrentUserArgumentResolver(UserAccountService userAccountService) {
        this.userAccountService = userAccountService;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(CurrentUser.class)
                && AppUser.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(
            MethodParameter parameter,
            ModelAndViewContainer mavContainer,
            NativeWebRequest webRequest,
            WebDataBinderFactory binderFactory
    ) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof OAuth2User principal)) {
            throw ApiException.unauthorized("Sign in with Google to continue.");
        }
        AppUser user = userAccountService.resolve(principal);
        CurrentUser annotation = parameter.getParameterAnnotation(CurrentUser.class);
        if (user.isSuspended() && (annotation == null || !annotation.allowSuspended())) {
            throw new ApiException(HttpStatus.FORBIDDEN, ErrorCodes.ACCOUNT_SUSPENDED,
                    "Your account is suspended. Contact support if you think this is a mistake.");
        }
        return user;
    }
}
