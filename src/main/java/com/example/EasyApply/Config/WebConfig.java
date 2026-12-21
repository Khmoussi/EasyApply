package com.example.EasyApply.Config;

import com.example.EasyApply.Services.UserAccountService;
import com.example.EasyApply.auth.CurrentUserArgumentResolver;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final UserAccountService userAccountService;

    public WebConfig(@Lazy UserAccountService userAccountService) {
        this.userAccountService = userAccountService;
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserArgumentResolver(userAccountService));
    }
}
