package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviders;
import org.springframework.web.servlet.HandlerInterceptor;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Applies the provider the visitor picked in the "Sign in with" dialog. The consent forms send it as
 * identity_provider; it is stored in the session before the controller runs, so Hola's own token for
 * the consent call, the sign-in, the callback and the sign-out all use that provider. An unknown id
 * is ignored and the previous choice, or the default, stays in place.
 */
public class IdentityProviderChoiceInterceptor implements HandlerInterceptor {
    public static final String PARAMETER = "identity_provider";

    private final IdentityProviders identityProviders;

    public IdentityProviderChoiceInterceptor(IdentityProviders identityProviders) {
        this.identityProviders = identityProviders;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String chosen = request.getParameter(PARAMETER);
        if ("POST".equalsIgnoreCase(request.getMethod()) && chosen != null && identityProviders.isChoice()) {
            identityProviders.select(request.getSession(), chosen);
        }
        return true;
    }
}
