package com.openbankproject.identityprovider.auth;

import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.servlet.http.HttpSession;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The identity providers Hola can sign in with, and which one the visitor chose.
 *
 * With only the oauth2.* settings there is a single provider and nothing to choose. To offer several,
 * list their ids in oauth2.providers and give each its own settings under oauth2.provider.ID.:
 *
 * <pre>
 * oauth2.providers=obp-oidc,keycloak
 * oauth2.provider.obp-oidc.name=OBP OpenID Connect
 * oauth2.provider.obp-oidc.public_url=https://oidc.example/obp-oidc
 * oauth2.provider.obp-oidc.client_id=...
 * oauth2.provider.obp-oidc.client_secret=...        (or jwk_private_key, with an optional jws_alg)
 * oauth2.provider.obp-oidc.redirect_uri=...         (optional, defaults to oauth2.redirect_uri)
 * </pre>
 *
 * The first one listed is the default. The choice is kept in the visitor's session, so the sign-in,
 * the return to /main.html, the data calls and the sign-out all use the same provider.
 */
@Component
public class IdentityProviders {
    private static final Logger log = LoggerFactory.getLogger(IdentityProviders.class);
    static final String SESSION_ATTRIBUTE = "hola.identity_provider";

    private final Map<String, IdentityProviderConfig> providers = new LinkedHashMap<>();

    @Autowired
    public IdentityProviders(Environment env, RestTemplate restTemplate) throws Exception {
        List<String> ids = Arrays.stream(env.getProperty("oauth2.providers", "").split(","))
                .map(String::trim).filter(StringUtils::isNotEmpty).collect(Collectors.toList());
        String sharedRedirectUri = env.getProperty("oauth2.redirect_uri");
        if (ids.isEmpty()) {
            providers.put("default", new IdentityProviderConfig("default", "OpenID Connect",
                    env.getProperty("oauth2.public_url", "http://localhost:9000/obp-oidc"),
                    env.getProperty("oauth2.client_id"), env.getProperty("oauth2.client_secret"),
                    env.getProperty("oauth2.jwk_private_key"), env.getProperty("oauth2.jws_alg"),
                    sharedRedirectUri, restTemplate));
        } else {
            for (String id : ids) {
                String prefix = "oauth2.provider." + id + ".";
                providers.put(id, new IdentityProviderConfig(id, env.getProperty(prefix + "name", id),
                        env.getProperty(prefix + "public_url"),
                        env.getProperty(prefix + "client_id"), env.getProperty(prefix + "client_secret"),
                        env.getProperty(prefix + "jwk_private_key"),
                        env.getProperty(prefix + "jws_alg", env.getProperty("oauth2.jws_alg")),
                        env.getProperty(prefix + "redirect_uri", sharedRedirectUri), restTemplate));
            }
        }
        for (IdentityProviderConfig provider : providers.values()) {
            provider.validate();
        }
        if (providers.size() == 1) {
            getDefault().loadOpenIdConfiguration(); // the only provider: Hola is of no use until it answers
        } else {
            for (IdentityProviderConfig provider : providers.values()) {
                if (provider.openIdConfigurationOrNull() == null) {
                    log.warn("Identity provider {} is not reachable yet; it is tried again when used", provider.getId());
                }
            }
        }
    }

    /** For tests and callers that already hold the providers; the first is the default. */
    public IdentityProviders(Collection<IdentityProviderConfig> configured) {
        configured.forEach(provider -> providers.put(provider.getId(), provider));
    }

    public Collection<IdentityProviderConfig> all() {
        return Collections.unmodifiableCollection(providers.values());
    }

    public IdentityProviderConfig get(String id) {
        return id == null ? null : providers.get(id);
    }

    public IdentityProviderConfig getDefault() {
        return providers.values().iterator().next();
    }

    /** Whether there is more than one provider, so that the visitor has something to choose. */
    public boolean isChoice() {
        return providers.size() > 1;
    }

    /** The provider of the current request's session, or the default one outside a request or before a choice. */
    public IdentityProviderConfig current() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes) {
            HttpSession session = ((ServletRequestAttributes) attributes).getRequest().getSession(false);
            return current(session);
        }
        return getDefault();
    }

    public IdentityProviderConfig current(HttpSession session) {
        if (session != null) {
            try {
                IdentityProviderConfig chosen = get((String) session.getAttribute(SESSION_ATTRIBUTE));
                if (chosen != null) {
                    return chosen;
                }
            } catch (IllegalStateException invalidated) {
                // the session was invalidated, which is what sign-out does: fall back to the default
            }
        }
        return getDefault();
    }

    /** Remember the visitor's choice; false when there is no such provider. */
    public boolean select(HttpSession session, String id) {
        if (!providers.containsKey(id)) {
            return false;
        }
        session.setAttribute(SESSION_ATTRIBUTE, id);
        return true;
    }

    /** The public keys of every provider that authenticates with private_key_jwt, for /.well-known/jwks.json. */
    public Map<String, Object> publicJwkSet() {
        List<Object> keys = new ArrayList<>();
        for (IdentityProviderConfig provider : providers.values()) {
            Object providerKeys = provider.publicJwkSet().get("keys");
            if (providerKeys instanceof Collection) {
                keys.addAll((Collection<?>) providerKeys);
            }
        }
        return Collections.singletonMap("keys", keys);
    }
}
