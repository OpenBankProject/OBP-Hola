package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.List;

/**
 * The identity providers the "Sign in with" dialog offers when the consent form is submitted, the way
 * Portal's login page does. The choice comes back with the form ({@link IdentityProviderChoiceInterceptor})
 * and sits in the session.
 *
 * Only IndexController renders the consent pages. Building the options asks each provider whether it
 * is reachable, which may mean fetching its discovery document, so the advice is kept off the JSON
 * calls and other controllers.
 */
@ControllerAdvice(assignableTypes = IndexController.class)
public class IdentityProviderOptions {

    @Resource
    private IdentityProviders identityProviders;

    /** The providers to offer; empty when there is only one, so that the form is sent without asking. */
    @ModelAttribute("idpProviders")
    public List<Option> identityProviderOptions(HttpSession session) {
        List<Option> options = new ArrayList<>();
        if (identityProviders == null || !identityProviders.isChoice()) {
            return options;
        }
        IdentityProviderConfig current = identityProviders.current(session);
        for (IdentityProviderConfig provider : identityProviders.all()) {
            options.add(new Option(provider.getId(), provider.getName(), provider.isAvailable(),
                    provider.getId().equals(current.getId())));
        }
        return options;
    }

    public static class Option {
        private final String id;
        private final String name;
        private final boolean available;
        private final boolean selected;

        Option(String id, String name, boolean available, boolean selected) {
            this.id = id;
            this.name = name;
            this.available = available;
            this.selected = selected;
        }

        public String getId() { return id; }
        public String getName() { return name; }
        public boolean isAvailable() { return available; }
        public boolean isSelected() { return selected; }
    }
}
