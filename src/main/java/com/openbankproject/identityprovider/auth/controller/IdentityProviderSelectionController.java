package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestParam;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.List;

/**
 * Lets the visitor pick which identity provider to sign in with, the way Portal's login page does.
 * The choice sits in the session; every page lists the providers through {@link #identityProviderOptions}.
 */
@Controller
@ControllerAdvice
public class IdentityProviderSelectionController {

    @Resource
    private IdentityProviders identityProviders;

    /** Pick a provider, then go back to the page the visitor was on. */
    @GetMapping("/idp/select")
    public String select(@RequestParam("provider") String provider,
                         @RequestParam(value = "return", required = false) String returnPath,
                         HttpSession session) {
        identityProviders.select(session, provider);
        return "redirect:" + safeLocalPath(returnPath);
    }

    /** Only paths on this server: no scheme, no host, no protocol-relative or backslash tricks. */
    public static String safeLocalPath(String path) {
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("\\")
                || path.contains("\r") || path.contains("\n") || path.contains(":")) {
            return "/";
        }
        return path;
    }

    /** The providers to offer; empty when there is only one, so that the pages show no selector. */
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
