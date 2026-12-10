# OBP-Hola

The Open Bank Project *Hola App* is a reference implementation of the OAuth2 authentication and consent flow. It demonstrates and tests OBP authentication, consent creation and data access via OBP API. It supports UK, Berlin Group, and OBP styles. Hola is written in Java / Spring Boot.

Hola App signs in with a standard OpenID Connect provider, selected by `oauth2.public_url`, or offers several and asks the user which one to sign in with when they create a consent (see [Several identity providers](#several-identity-providers)):
- **OBP-OIDC** (default) — the Open Bank Project's built-in OIDC provider
- **Keycloak** — with [OBP-Keycloak-Provider](https://github.com/OpenBankProject/OBP-Keycloak-Provider); see [PrepareKeyCloakClientJwks.md](PrepareKeyCloakClientJwks.md)
- other standard providers, such as [Ory Hydra](https://www.ory.sh/hydra)

A working Hola App setup can be used to drive automatic tests using [OBP Selenium](https://github.com/OpenBankProject/OBP-Selenium).

## Build with maven

Check out the code from this repository and build it by running `mvn clean package` inside the main folder.

The resulting JAR file of Hola App will be in the `target` folder.

## Prepare truststore
Assuming OBP-API server URL is: `apisandbox.openbankproject.com`

Assuming Hydra server URL is: `oauth2.openbankproject.com`

- retrieve OBP API and Hydra server certificates:

    `openssl s_client -servername apisandbox.openbankproject.com -connect apisandbox.openbankproject.com:443 </dev/null 2>/dev/null | openssl x509 -inform PEM -outform DER -out obp-api.cer`

    `openssl s_client -servername oauth2.openbankproject.com -connect oauth2.openbankproject.com:443 </dev/null 2>/dev/null | openssl x509 -inform PEM -outform DER -out hydra.cer`

- import both certificates to truststore.jks:

    `keytool -import -alias api -keystore truststore.jks -file obp-api.cer`
    
    `keytool -import -alias hydra -keystore truststore.jks -file hydra.cer`
    
## Prepare keystore

If mTLS is enabled on the OBP API instance, the client key needs to be signed by OBP API client CA. Else, any self-signed certificate will do. Continuing assuming you have `client.key` and `client.crt`:

- convert client key and cert to client-cert.p12:
  
    `openssl pkcs12 -export -in client.crt -inkey client.key -certfile user.crt -out client-cert.p12`

- import client-cert.p12 to keystore.jks:

    `keytool -importkeystore -srckeystore client-cert.p12 -srcstoretype pkcs12 -destkeystore keystore.jks`

## Adjust application.properties file

Create `application.properties` according to `application.properties.example`:

* `oauth2.public_url` is the issuer URL of the OIDC provider; Hola reads `<oauth2.public_url>/.well-known/openid-configuration`. It defaults to OBP-OIDC at `http://localhost:9000/obp-oidc`.
* `obp.base_url` is the main URL of the OBP instance.
* Fill in the locations and passphrases of the previously created keystore and truststore into `mtls.keyStore` and `mtls.trustStore` props
* Register a new API key on the OBP instance, e.g. https://apisandbox.openbankproject.com/consumer-registration and copy and paste all props below "OAuth2:" into  `application.properties`:
  * `oauth2.client_id`
  * `oauth2.redirect_uri`
  * `oauth2.client_scope`
  * either `oauth2.client_secret` (client secret authentication), or `oauth2.jwk_private_key` and `oauth2.jws_alg` (`private_key_jwt`; the public key is then served at `/.well-known/jwks.json`). Exactly one of the two must be set.
* All other props can be left at default values.

### OBP-OIDC (default)

OBP-OIDC uses `client_secret` authentication and supports the `code` response type. No JWK private key configuration is needed:

```properties
oauth2.public_url=http://localhost:9000/obp-oidc
oauth2.client_id=your_client_id
oauth2.client_secret=your_client_secret
```

### Keycloak

Point `oauth2.public_url` at the realm and use either a client secret or `private_key_jwt`:

```properties
oauth2.public_url=https://keycloak.example.com/realms/obp
oauth2.client_id=your_client_id
oauth2.jwk_private_key={"kty":"EC","crv":"P-256","d":"...","x":"...","y":"..."}
oauth2.jws_alg=ES256
```

Client setup, and which consent flows work through Keycloak, are described in [PrepareKeyCloakClientJwks.md](PrepareKeyCloakClientJwks.md).

### Several identity providers

To let the user choose, as Portal does, list the providers in `oauth2.providers` and give each its own settings under `oauth2.provider.<id>.`. The first one is the default. When the user clicks Create Consent, Hola then asks "Sign in with" which provider to use, as Portal's login page does; the choice is sent with the form as `identity_provider` and kept in the session, so the consent, the sign-in, the return to `/main.html`, the data calls and the sign-out all use the same provider and its client. Each provider's client must have the redirect URI registered (it defaults to `oauth2.redirect_uri`). A provider that is down at startup is shown as unavailable and picked up once it answers.

```properties
oauth2.providers=obp-oidc,keycloak
oauth2.redirect_uri=https://hola.example.com/main.html

oauth2.provider.obp-oidc.name=OBP OpenID Connect
oauth2.provider.obp-oidc.public_url=https://oidc.example.com/obp-oidc
oauth2.provider.obp-oidc.client_id=your_obp_oidc_client_id
oauth2.provider.obp-oidc.client_secret=your_obp_oidc_client_secret

oauth2.provider.keycloak.name=Keycloak
oauth2.provider.keycloak.public_url=https://keycloak.example.com/realms/obp
oauth2.provider.keycloak.client_id=your_keycloak_client_id
oauth2.provider.keycloak.client_secret=your_keycloak_client_secret
# or oauth2.provider.keycloak.jwk_private_key=... and oauth2.provider.keycloak.jws_alg=ES256
```

Without `oauth2.providers`, the single provider configured by `oauth2.public_url`, `oauth2.client_id` and the other `oauth2.*` settings is used and no selector is shown.

## Build and Run

The quickest way to build and run:

```bash
./build_and_run.sh
```

This will build with Maven and start the app. You can pass Spring Boot arguments, e.g.:

```bash
./build_and_run.sh --oauth2.public_url=https://oauth2.example.com
```

Or manually:

```bash
mvn clean package -DskipTests
java -jar target/obp-hola-app-0.0.29-SNAPSHOT.jar
```

While the app is running, point your browser to the configured port on localhost (e.g. `http://localhost:8087`) to start the consent flow.

## Build and Run in Docker/Kubernetes

The included Dockerfile will build Hola using Maven and create an image.

Please see `application.properties.docker` for all vars to pass to the container for configuration. Key environment variables include:

* `OAUTH2_PROVIDER` — `obp-oidc` (default) or `hydra`
* `OAUTH_2_PUBLIC_URL` — URL of the OIDC provider
* `OAUTH2_CLIENT_ID`, `OAUTH2_CLIENT_SECRET` — client credentials

## Screenshots of the app

### Landing page
![alt text](https://github.com/OpenBankProject/OBP-Hola/blob/a124b6ace05e35e763e292144c507f2caa675159/src/main/resources/static.screenshots/index.png?raw=true)
### Berlin Group Flow
![alt text](https://github.com/OpenBankProject/OBP-Hola/blob/a124b6ace05e35e763e292144c507f2caa675159/src/main/resources/static.screenshots/index_bg.png?raw=true)

#### Signing Berlin Group requests

OBP-API can require every Berlin Group request to carry the NextGenPSD2 headers (`berlin_group_mandatory_headers`): Date, Digest, Signature, TPP-Signature-Certificate, X-Request-ID, PSU-IP-Address, PSU-Device-ID and PSU-Device-Name, plus TPP-Redirect-URI on a consent request. To send them, give Hola a TPP signing key and its certificate as PEM files:

```
berlin_group.signing.private_key_path=/path/to/tpp-key.pem
berlin_group.signing.certificate_path=/path/to/tpp.pem
```

Hola then signs `digest`, `x-request-id` and, when the request sends them, `psu-id`, `psu-corporate-id` and `tpp-redirect-uri`, as section 12.2 of the Implementation Guidelines says. The Date header is sent but not signed. The key may be RSA (`rsa-sha256`) or EC (`ecdsa-sha256`), in PKCS#8 or PKCS#1 form. OBP-API has to trust the certificate's issuer, through its `truststore.path.tpp_signature` store. Set both properties or neither: setting only one stops Hola at startup.

PSU-Device-Name is `OBP-Hola` unless `berlin_group.psu_device_name` says otherwise, and PSU-Device-ID is a UUID derived from that name unless `berlin_group.psu_device_id` gives one. PSU-IP-Address is the address of the host Hola runs on. When signing is on, it replaces `force_jws` for Berlin Group calls.
### Consents
![alt text](https://github.com/OpenBankProject/OBP-Hola/blob/a124b6ace05e35e763e292144c507f2caa675159/src/main/resources/static.screenshots/consent.png?raw=true)
### Get Accounts, Balances and Transactions
![alt text](https://github.com/OpenBankProject/OBP-Hola/blob/a124b6ace05e35e763e292144c507f2caa675159/src/main/resources/static.screenshots/accounts.png?raw=true)

Copyright TESOBE GmbH 2020-2025
