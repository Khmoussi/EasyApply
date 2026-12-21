package com.example.EasyApply.Config;

import com.example.EasyApply.auth.JpaOAuth2AuthorizedClientService;
import com.example.EasyApply.auth.OAuthCredentialRepository;
import com.example.EasyApply.auth.TokenCipher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
public class OAuthClientConfig {

    /** Replaces Spring Boot's in-memory store: Google tokens survive restarts and serve background sending. */
    @Bean
    public JpaOAuth2AuthorizedClientService authorizedClientService(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuthCredentialRepository oauthCredentialRepository,
            TokenCipher tokenCipher,
            PlatformTransactionManager transactionManager
    ) {
        return new JpaOAuth2AuthorizedClientService(
                clientRegistrationRepository, oauthCredentialRepository, tokenCipher, transactionManager);
    }
}
