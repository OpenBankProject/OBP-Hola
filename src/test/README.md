# Tests

`mvn -B verify` runs every test below, then writes the coverage report to `target/site/jacoco/` and
fails the build when line or branch coverage drops under the minimums in `pom.xml`. CI
(`.github/workflows/test.yml`) runs the same command on every push and pull request and keeps the
surefire and coverage reports as artifacts.

Nothing here needs a running OBP-API, identity provider or Redis. Controller tests use standalone
MockMvc with the outbound `RestTemplate` bound to `MockRestServiceServer`. Tests that need the real HTTP
client, its interceptors or TLS start local servers (`testsupport/FakeUpstream`, a JDK `HttpsServer`).
Keys and certificates are generated per run (`testsupport/TestCertificates`, `testsupport/IdTokens`).

A rule several tests share: Hola calls OBP-API with the consent (`Consent-Id`, or `Consent-ID` for
Berlin Group), `Consumer-Key` and its own client-credentials token. The PSU's access token is never
requested and never sent.

All paths below are under `src/test/java/com/openbankproject/`.

## Map of the application to its tests

| Area | What is covered | Test classes |
|---|---|---|
| All five consent flows, end to end | The whole application (`@SpringBootTest`) against a fake identity provider and OBP-API over HTTP: UK v3.1, UK v4.0.1, OBP, VRP and Berlin Group. Each goes from the form to the provider redirect and the callback (state, nonce, c_hash/s_hash/at_hash, consent id from the id_token or from the consent request), then the data reads and payments. Also covers CSRF on forms, refused consents, escaped error text, the repeated callback, logout and page rendering. Every call is checked for Hola's own token only. | `identityprovider/auth/ConsentFlowsEndToEndTest` |
| Application context, provider choice, Berlin Group payment over CSRF | Startup with two providers, "Sign in with" on the pages, choosing Keycloak or the default, the payment POST with and without the CSRF token, and `/bg-payment-return` | `identityprovider/auth/ObpHolaApplicationTests` |
| Consent form pages (`/`, `/index_uk`, `/index_uk4`, `/index_bg`, `/index_obp`, `/index_obp_vrp`, `/consents`) | Standards shown, UK permission scopes, bank list sorted, bank list refused or empty or unreachable, unexpected failures, errors on the Referer | `identityprovider/auth/controller/ConsentPagesTest`, `ErrorPageTextTest` |
| Lodging consents (`POST /request_consents`, `_uk4`, `_bg`, `_obp`, `_obp_vrp`, `/administrate_consents`) | Request bodies and headers, the authorization redirect and what the session keeps (state, nonce, PKCE), private_key_jwt request objects, Berlin Group SCA redirect and TPP headers, OBP account rows, VRP limits. Error paths: OBP refusals with and without a body, refused client token, unreachable services, unparseable form values, a missing permission. | `identityprovider/auth/controller/ConsentRequestsTest`, `VrpConsentRequestTest`, `ObpConsentButtonsTest` |
| Authorisation callback (`/main` with code, id_token, state) and consent callback (`/main` with consent_id) | Wrong state, hash mismatches, expired or forged id_tokens, a UK consent that cannot be swapped, the OBP consent read from the consent request, statuses ACCEPTED/VALID/AUTHORISED/REJECTED, the browser Back button | `identityprovider/auth/controller/AuthorisationCallbackTest`, `CallbackChecksAndMainPageTest` |
| Main page | Model for each flow; UK v4.0.1 consent read back with Consent-Id and Hola's token (permissions de-duplicated, odd shapes, failures); Berlin Group consent information | `identityprovider/auth/controller/CallbackChecksAndMainPageTest`, `BerlinGroupConsentInfoTest` |
| Data reads (UK v3.1, UK v4.0.1, Berlin Group, OBP-native, mTLS info, consent info, revoke) | The headers on every call; UK and Berlin Group pass OBP's error status and body through; OBP-native calls return OBP's error JSON with 200, which the page script reads; a missing client token gives 502 on every call; PSU-IP-Address | `identityprovider/auth/controller/UkConsentCallsTest`, `BerlinGroupConsentCallsTest`, `DataCallErrorsTest` |
| Payments | OBP COUNTERPARTY/SEPA/ACCOUNT bodies and headers; Berlin Group `POST /initiate_payment_bg` (Berlin Group session required, TPP redirect URIs) and `/bg-payment-return` (status, declined, errors) | `identityprovider/auth/controller/ObpConsentButtonsTest`, `BerlinGroupPaymentRedirectTest`, `ConsentFlowsEndToEndTest` |
| Logout | Hola's session ends; refresh token revoked or not; provider end-session redirect with id_token_hint or back to Hola; provider unreachable | `identityprovider/auth/controller/LogoutControllerTest` |
| Identity providers | Discovery, several providers and the default, session choice, client_secret vs private_key_jwt, key and algorithm checks, JWKS publishing, id_token verification (signature, rotated keys, issuer, audience/azp, expiry, nonce), retry after a failed discovery | `identityprovider/auth/IdentityProviderConfigTest`, `IdentityProvidersTest`, `IdTokenVerificationTest` |
| "Sign in with" choice | Interceptor applies the choice only on a POST and only with several providers; options in the model; JSON calls do not build them | `identityprovider/auth/controller/IdentityProviderChoiceTest`, `IdentityProviderChoiceRulesTest`, `IdentityProviderOptionsTest` |
| HTTP client (`RestTemplateConfig`) | Default JSON content type, X-Request-ID on Berlin Group calls, call log, force_jws request signing and response verification, mTLS with key and trust stores, connect/read timeouts, force_jws setting parsing | `identityprovider/auth/RestTemplateConfigHttpTest`, `RestTemplateTimeoutsTest`, `ForceJwsStandardsTest` |
| JWS signatures (`JwsUtil`) | Detached signature header, sign/verify round trip, wrong certificate, payload, body or signing time, missing signing time, digest | `JwsUtilTest` |
| Call log | Redaction of tokens, secrets and Authorization headers; keyed by session; Redis down does not break calls or pages | `RequestResponseLoggerTest`, `RedisServiceTest` |
| Error pages | GlobalExceptionHandler for missing fields, unmatched forms and unhandled failures; escaping of text taken from a URL | `identityprovider/auth/controller/ErrorAdviceAndJwksTest`, `ErrorPageTextTest` |
| JWKS endpoint | `/.well-known/jwks.json` holds only public keys of providers that sign | `identityprovider/auth/controller/ErrorAdviceAndJwksTest`, `IdentityProvidersTest` |
| Health | `/alive`, `/health`, `/status` as JSON and HTML (503 on a core failure, escaping, stale results), summary rules, background checks of OBP-API, each provider and Redis | `health/AliveControllerTest`, `health/StatusControllerTest`, `health/HealthSummaryTest`, `health/HealthCheckRegistryTest` |
| Session and helpers | SessionData, SessionUtils, DateTimeUtils, PKCE (RFC 7636 example), bank sorting, the Berlin Group consent body | `SessionHelpersTest`, `identityprovider/auth/util/PKCEUtilTest`, `identityprovider/auth/VO/BanksTest`, `model/PostConsentJsonTest` |
| OBP-API version guard | No source builds an OBP-API path below v5.1.0 | `identityprovider/auth/controller/ObpApiVersionTest` |

## Test support

- `testsupport/FakeUpstream`: a local HTTP server that records every request (method, path, headers, body) and answers fixed or computed replies.
- `testsupport/IdTokens`: signs id_tokens with c_hash, s_hash, at_hash, nonce and consent_id, the way a provider does.
- `testsupport/TestCertificates`: self-signed RSA certificates and JKS key and trust stores, made fresh for each run.
- `identityprovider/auth/controller/IndexControllerFixture`: an `IndexController` configured like `application.properties`. Its outbound calls are intercepted and the client-credentials token request is really made.

## Coverage

Plain request and response classes are excluded from the measure: classes that only have fields,
getters and setters, plus the `main()` launcher. The `pom.xml` lists them. Classes with logic stay in
the measure: `PostConsentJson`, `Banks` and `SessionData`. Some lines stay unreached on purpose. These
are catch blocks for exceptions the JDK cannot throw there (for example `UnsupportedEncodingException`
for UTF-8 and `UnknownHostException` for the local host) and `printStackTrace` branches for I/O errors
on in-memory streams.
