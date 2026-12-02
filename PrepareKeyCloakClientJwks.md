# Using Hola with Keycloak

Hola signs in with any standard OpenID Connect provider. OBP-OIDC is the default; this page covers
Keycloak. Checked with Keycloak 26.5.3 and OBP-Keycloak-Provider 2.0.1 (the user-storage provider
that lets Keycloak log in OBP users). This is a development setup; review it before using it anywhere else.

## Client authentication

Hola authenticates to the token endpoint in one of two ways. Set exactly one of them; Hola refuses
to start with both or neither.

| Keycloak client authenticator | Hola properties |
|---|---|
| Client Id and Secret | `oauth2.client_secret=<the client secret>` |
| Signed JWT (`private_key_jwt`) | `oauth2.jwk_private_key=<private JWK>` and `oauth2.jws_alg=ES256` (or the RS/PS algorithm matching the key) |

Common properties:

```properties
oauth2.public_url=https://<keycloak host>/realms/<realm>
oauth2.client_id=<the Keycloak client id>
oauth2.redirect_uri=https://<hola host>/main.html
```

With `private_key_jwt`, Hola also sends the authorization parameters (consent id and PKCE challenge
included) as a signed request object, and serves the public half of the key at
`/.well-known/jwks.json`. Nothing has to be copied into a static file.

## Creating a key for private_key_jwt

```bash
# EC P-256 private key
openssl ecparam -name prime256v1 -genkey -noout -out private_key.pem
```

Convert it to a private JWK with any JOSE tool, for example Python's `jwcrypto`:

```python
from jwcrypto import jwk
with open("private_key.pem", "rb") as f:
    print(jwk.JWK.from_pem(f.read()).export_private())
```

Put the printed JSON into `oauth2.jwk_private_key` (or the `OAUTH2_JWK_PRIVATE_KEY` environment
variable in the Docker image). A `kid` is optional: without one Hola uses the RFC 7638 thumbprint.
Keep the private key out of the repository.

## The Keycloak client

In the realm, create an OpenID Connect client with:

- **Client authentication** on, and the authenticator from the table above. For Signed JWT, choose
  the signature algorithm that matches `oauth2.jws_alg`.
- **Keys** tab (Signed JWT only): turn on **Use JWKS URL** and set it to
  `https://<hola host>/.well-known/jwks.json`. The URL must be reachable from Keycloak itself, e.g.
  `http://host.docker.internal:<port>/.well-known/jwks.json` when Keycloak runs in a container and
  Hola on the host.
- **Service accounts roles** on, so Hola can get a `client_credentials` token for creating consents.
- **Standard flow** and **Implicit flow** on (Hola uses the `code id_token` response type) and the
  Hola redirect URI as a valid redirect URI.
- Optional client scopes named `offline` and the permission codes Hola sends as scopes
  (`ReadAccountsBasic`, `ReadBalances`, ...). Keycloak answers `invalid_scope` to scopes it does not
  know.

Importing the key instead of using a JWKS URL does not work on 26.5.3: uploading a JWK Set through
the admin REST API fails with `certificate-not-found`, and an uploaded public key PEM is stored but
client authentication then fails with `client_credentials_setup_required`. On 26.1.2 the import was
blocked by https://github.com/keycloak/keycloak/issues/37066.

## What works through Keycloak

- Consent creation for every standard: Hola's `client_credentials` token from Keycloak, with either
  authenticator, is accepted by OBP-API.
- Berlin Group: the PSU approves the consent on Portal through OBP-API's `scaRedirect` link, which
  does not depend on the identity provider Hola uses.
- The PSU can log in at Keycloak and come back to Hola; Hola checks the `id_token` hashes and, as with
  every provider, never exchanges the code for the PSU's access token.

## UK, OBP and OBP VRP consents

With OBP-OIDC, the identity provider sends the PSU to Portal to approve the consent and then back to
Hola. Keycloak has no such step of its own, so it needs the consent authenticator from
`OBP-Keycloak-Provider` (`io.tesobe.consent`): added to the realm's browser flow ahead of the login form, it sends the PSU to Portal when the authorization request carries `consent_id` (UK) or
`consent_request_id` (OBP, OBP VRP), comes back through `{issuer}/consent-callback`, reads the consent
from OBP-API (`GET /obp/v7.0.0/oidc/consents/CONSENT_ID`, needs `CanGetOidcConsent`) and only logs the
PSU in when OBP-API says it was approved and lodged by this client. Without it the consent stays
unapproved and data calls fail with `OBP-35005: Consent-Id is not in status AUTHORISED`.

Keycloak does not put `consent_id` in the `id_token`. For OBP and OBP VRP, Hola then asks OBP-API for the
consent of the consent request it lodged (`GET /obp/v5.1.0/consumer/consent-requests/CONSENT_REQUEST_ID/consents`,
with its own client-credentials token) and uses it once its status is approved.

Behind nginx, raise `nginx.ingress.kubernetes.io/proxy-buffer-size` (for example `32k`) on the Keycloak
ingress: Keycloak's response headers on the authorization endpoint can exceed the default buffer, and
the browser then gets `502 Bad Gateway` ("upstream sent too big header" in the ingress log).

Berlin Group needs these OBP-API properties for Hola, whichever identity provider is used:
`psu_authentication_method=redirection`, `psu_authentication_method_sca_redirect_url` pointing at
Portal's `/confirm-bg-consent-request?CONSENT_ID=PLACEHOLDER`, and the Portal consumer(s) listed in
`sca_front_end_consumer_ids` (one entry per identity provider Portal logs in through). Hola does not
sign Berlin Group requests, so `berlin_group_mandatory_headers` must not require the signing headers.
