package com.openbankproject.identityprovider.auth;

import com.openbankproject.identityprovider.auth.controller.IdentityProviderChoiceInterceptor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import javax.annotation.Resource;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    @Resource
    private IdentityProviders identityProviders;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new IdentityProviderChoiceInterceptor(identityProviders));
    }
}
