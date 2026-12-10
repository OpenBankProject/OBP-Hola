package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviders;

import com.openbankproject.identityprovider.auth.VO.AccountDataValue;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.model.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.annotation.Resource;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import java.io.IOException;
import java.util.HashMap;

@RestController
public class OtherController {
    private static final Logger logger = LoggerFactory.getLogger(OtherController.class);
    
    // UK Open Banking
    @Value("${obp.base_url}/open-banking/v3.1/accounts")
    private String getAccountsUrl;
    
    @Value("${obp.base_url}/open-banking/v3.1/accounts/ACCOUNT_ID")
    private String getAccountUrl;
    
    @Value("${obp.base_url}/open-banking/v3.1/accounts/ACCOUNT_ID/balances")
    private String getBalanceUrl;
    
    @Value("${obp.base_url}/open-banking/v3.1/accounts/ACCOUNT_ID/transactions")
    private String getTransactionsUrl;

    // UK Open Banking v4.0.1
    @Value("${obp.base_url}/open-banking/v4.0.1/aisp/accounts")
    private String getAccountsUrlV401;

    @Value("${obp.base_url}/open-banking/v4.0.1/aisp/accounts/ACCOUNT_ID")
    private String getAccountUrlV401;

    @Value("${obp.base_url}/open-banking/v4.0.1/aisp/accounts/ACCOUNT_ID/balances")
    private String getBalanceUrlV401;

    @Value("${obp.base_url}/open-banking/v4.0.1/aisp/accounts/ACCOUNT_ID/transactions")
    private String getTransactionsUrlV401;

    // Berlin Group
    @Value("${obp.base_url}/berlin-group/v1.3/accounts")
    private String getBerlinGroupAccountsUrl;

    @Value("${obp.base_url}/berlin-group/v1.3/accounts/ACCOUNT_ID")
    private String getBerlinGroupAccountUrl;

    @Value("${obp.base_url}/berlin-group/v1.3/accounts/ACCOUNT_ID/balances")
    private String getBerlinGroupBalanceUrl;

    // bookingStatus is mandatory on this endpoint in the Berlin Group specification, and OBP-API
    // enforces it: no default, and it rejects anything but booked, pending or both with OBP-10034.
    // The call has never carried it, so it could not have succeeded -- until the consent fixes
    // above that failure was masked by an earlier one. "both" asks for booked and pending
    // together, which is the fullest answer and what a demo client wants to show.
    @Value("${obp.base_url}/berlin-group/v1.3/accounts/ACCOUNT_ID/transactions?bookingStatus=both")
    private String getBerlinGroupTransactionsUrl;
    
    @Value("${obp.base_url}/berlin-group/v1.3/payments/sepa-credit-transfers")
    private String initiatePaymentBerlinGroupUrl;
    
    // OBP
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/private")
    private String getObpAccountsUrl;

    @Value("${obp.base_url}/obp/v5.1.0/my/banks/BANK_ID/accounts/ACCOUNT_ID/account")
    private String getCoreAccountById;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID")
    private String getCoreAccountByIdThroughView;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/balances")
    private String getBankAccountBalances;  
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID/balances")
    private String getBankAccountBalancesThroughView;
    
    @Value("${obp.base_url}/obp/v5.1.0/my/banks/BANK_ID/accounts/ACCOUNT_ID/transactions")
    private String getCoreTransactionsForBankAccount;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transactions")
    private String getTransactionsForBankAccount;
    
    @Value("${obp.base_url}/obp/v5.1.0/consumer/current/consents/CONSENT_ID")
    private String getConsentByConsentId;
    
    @Value("${obp.base_url}/obp/v5.1.0/my/consent/current")
    private String selfRevokeConsentUrl;
    
    @Value("${obp.base_url}/obp/v5.1.0/my/mtls/certificate/current")
    private String mtlsClientCertificateInfo;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/counterparties")
    private String getExplicitCounterpartiesForAccount;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transaction-request-types/COUNTERPARTY/transaction-requests")
    private String makePaymentCouterpartyObp;
    
    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transaction-request-types/SEPA/transaction-requests")
    private String makePaymentSepaObp;

    @Value("${obp.base_url}/obp/v5.1.0/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transaction-request-types/ACCOUNT/transaction-requests")
    private String makePaymentAccountObp;

    @Resource
    private IdentityProviders identityProviders;

    /** The client id of the identity provider the visitor signed in with. */
    private String consumerKey() {
        return identityProviders.current().getClientId();
    }

    @Resource
    private IndexController indexController;

    @Resource
    private RestTemplate restTemplate;

    // UK Open Banking v3.1 and v4.0.1
    //
    // The consent is the whole credential for the PSU: these calls carry only the consent the PSU
    // authorised, never an access token of theirs. The Authorization header holds the application's
    // own client-credentials token, which says who is asking and not on whose behalf. That mirrors
    // the Berlin Group and OBP-native flows below.
    //
    // UK Open Banking's own specification binds a consent to an OAuth2 access token (a consent_id
    // claim OBP-API reads via checkUKConsent), and OBP-API still accepts that. Presenting the
    // consent on its own is an OBP extension: OBP-API's authentication dispatcher resolves the
    // consent behind Consent-Id, sees it was created by the UK standard, and validates it through
    // applyUKRules -- same gates as the token path, PSU resolved from the consent itself.
    //
    // Consumer-Key is required alongside it: OBP-API matches the requesting consumer against the
    // one the consent was lodged with, and rejects a mismatch with OBP-35015.
    //
    // Hola's own client-credentials token goes with them. A client id is not a secret, and an OBP
    // Consumer created on first sight of a token keeps a generated key, so Consumer-Key alone cannot
    // prove which application is asking -- with the client id there, OBP-API finds no Consumer and
    // answers OBP-35022. OBP-API takes the TPP from the token and still requires it to be the one the
    // consent was lodged with. It is the application's token, never the PSU's.
    //
    // Note the capitalisation. `Consent-Id` is the OBP/UK spelling; `Consent-ID` is Berlin Group's
    // and routes into the BG consent path, which rejects a UK consent with OBP-35036.
    private HttpHeaders ukConsentHeaders(HttpSession session) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", SessionData.getConsentId(session));
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        return headers;
    }

    @GetMapping("/account")
    public Object getAccounts(HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<AccountDataValue> exchange = restTemplate.exchange(getAccountsUrl, HttpMethod.GET, entity, AccountDataValue.class);
            return exchange.getBody().getData();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getAccounts", e);
        }
    }
    @GetMapping("/account/{accountId}")
    public Object getAccount(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getAccountUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getAccount", e);
        }
    }

    @GetMapping("/balances/account_id/{accountId}")
    public Object getBalances(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBalanceUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getBalances", e);
        }
    }
    @GetMapping("/transactions/account_id/{accountId}")
    public Object getTransactions(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getTransactionsUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getTransactions", e);
        }
    }

    @GetMapping("/account_uk4")
    public Object getAccountsV401(HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<AccountDataValue> exchange = restTemplate.exchange(getAccountsUrlV401, HttpMethod.GET, entity, AccountDataValue.class);
            return exchange.getBody().getData();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getAccountsV401", e);
        }
    }

    @GetMapping("/account_uk4/{accountId}")
    public Object getAccountV401(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getAccountUrlV401.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getAccountV401", e);
        }
    }

    @GetMapping("/balances_uk4/account_id/{accountId}")
    public Object getBalancesV401(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBalanceUrlV401.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getBalancesV401", e);
        }
    }
    @GetMapping("/transactions_uk4/account_id/{accountId}")
    public Object getTransactionsV401(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(ukConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getTransactionsUrlV401.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getTransactionsV401", e);
        }
    }

    /**
     * Forward an OBP-API client error to the browser verbatim, preserving its status code.
     *
     * Without this the exception reaches the generic handler and the caller sees a 500 with the
     * real cause lost -- which is precisely how a consent rejection used to disappear silently.
     * Server errors (5xx) are passed through the same way, so a failed call never shows as a 200.
     * The body is passed through unparsed so the OBP error code survives intact for the page to
     * render: OBP-35005 (consent not AUTHORISED), OBP-35015 (consent belongs to another consumer),
     * OBP-35036 (consent belongs to another API standard), OBP-35004 (bad consent signature).
     */
    private ResponseEntity<String> passThroughObpError(String operation, HttpStatusCodeException e) {
        logger.warn(operation + " failed: " + e.getStatusCode() + " " + e.getResponseBodyAsString());
        return ResponseEntity.status(e.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(e.getResponseBodyAsString());
    }


    // Berlin Group
    //
    // Consent-ID is Berlin Group's spelling and is what routes the request into OBP-API's Berlin
    // Group consent path (`Consent-Id` is the OBP/UK spelling and routes elsewhere).
    //
    // Consumer-Key has to travel with it. OBP-API matches the requesting consumer against the one
    // the consent was lodged with; with no way to identify the caller the check sees consumer_id
    // NONE, cannot match, and answers OBP-35001 -- indistinguishable, from the browser, from a
    // consent that genuinely does not exist. The UK calls above and the OBP-native ones below have
    // always sent it; Berlin Group was the one standard here that did not.
    //
    // Hola's own client-credentials token goes with them. A client id is not a secret, and an OBP
    // Consumer created on first sight of a token keeps a generated key, so Consumer-Key alone cannot
    // prove which application is asking. OBP-API takes the TPP from the token and still requires it
    // to be the one the consent was lodged with. It is the application's token, never the PSU's: the
    // consent alone carries the PSU's authority.
    private HttpHeaders bgConsentHeaders(HttpSession session) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-ID", SessionData.getConsentId(session));
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        String psuIpAddress = psuIpAddress();
        if (psuIpAddress != null) {
            headers.add("PSU-IP-Address", psuIpAddress);
        }
        return headers;
    }

    /**
     * The address of the browser that asked for this call. NextGenPSD2 has the TPP send PSU-IP-Address
     * if and only if the PSU initiated the request, and every Berlin Group call Hola makes comes from
     * the PSU pressing a button. Without it OBP-API takes the call for unattended access and counts it
     * against the consent's frequencyPerDay, so a few clicks would end in OBP-10018.
     */
    private static String psuIpAddress() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof ServletRequestAttributes)) {
            return null;
        }
        return psuIpAddress(((ServletRequestAttributes) attributes).getRequest());
    }

    /** The first X-Forwarded-For entry when Hola runs behind a proxy, else the peer address. */
    static String psuIpAddress(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.trim().isEmpty()) {
            return forwarded.split(",")[0].trim();
        }
        String remote = request.getRemoteAddr();
        return remote == null || remote.isEmpty() ? null : remote;
    }

    /**
     * Hola's own client-credentials token. Any failure to get it -- the identity provider down, its
     * discovery document unreadable, the token endpoint refusing the client -- is a failure of an
     * upstream service, not of the call the browser asked for, and surfaces as a 502 (see
     * {@link #handleClientTokenUnavailable}). An HttpStatusCodeException from the token endpoint must
     * not reach the handlers' own catch blocks, which pass OBP-API's errors through as OBP's answer.
     */
    private String clientCredentialsToken() {
        try {
            return indexController.getClientCredentialsToken();
        } catch (java.text.ParseException | com.nimbusds.jose.JOSEException | RuntimeException e) {
            throw new ClientTokenUnavailableException(e);
        }
    }

    /** Hola could not obtain its own client-credentials token from the identity provider. */
    static class ClientTokenUnavailableException extends RuntimeException {
        ClientTokenUnavailableException(Throwable cause) {
            super("Hola could not obtain its client-credentials token from the identity provider: "
                    + cause.getMessage(), cause);
        }
    }

    /** JSON for the page script (renderObpError shows the message), with a 502 rather than a 200. */
    @ExceptionHandler(ClientTokenUnavailableException.class)
    ResponseEntity<java.util.Map<String, Object>> handleClientTokenUnavailable(ClientTokenUnavailableException e) {
        logger.warn(e.getMessage());
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("code", HttpStatus.BAD_GATEWAY.value());
        body.put("message", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).contentType(MediaType.APPLICATION_JSON).body(body);
    }

    @GetMapping("/account_bg")
    public Object getAccountsBerlinGroup(HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpEntity<String> entity = new HttpEntity<>(bgConsentHeaders(session));
        logger.debug("Consent-ID: " + consentId);

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBerlinGroupAccountsUrl, HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            // Pass OBP's own error through, as the UK calls do, rather than guessing at a cause.
            //
            // This used to answer 200 with a hint that asserted the consent "was never confirmed
            // via SCA and is still in status received". That was one possible cause presented as
            // the certain one, and it outlived the situation it described: Hola does drive SCA
            // now, and the same message was still shown for a consent that had completed it and
            // was valid -- for a while it was the only thing on screen while the real cause was a
            // missing Consumer-Key header. A guess that cannot be wrong out loud is worse than no
            // guess: OBP's own code says which of OBP-35001, OBP-35005, OBP-20017 it actually is.
            return passThroughObpError("getAccountsBerlinGroup", e);
        }
    }
    @GetMapping("/account_bg/{accountId}")
    public Object getAccountBerlinGroup(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(bgConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBerlinGroupAccountUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getAccountBerlinGroup", e);
        }
    }
    @GetMapping("/balances_bg/account_id/{accountId}")
    public Object getBalanceBerlinGroups(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(bgConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBerlinGroupBalanceUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity, HashMap.class);
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getBalanceBerlinGroups", e);
        }
    }
    /** Session attributes of the Berlin Group payment in progress, shown on the main page. */
    static final String BG_PAYMENT_ID = "bgPaymentId";
    static final String BG_PAYMENT_STATUS = "bgPaymentStatus";
    static final String BG_PAYMENT_OUTCOME = "bgPaymentOutcome";
    static final String BG_PAYMENT_ERROR = "bgPaymentError";
    private static final String BG_PAYMENT_RETURN_PATH = "/bg-payment-return";

    /**
     * Initiates a Berlin Group payment the way a TPP does in the Redirect SCA approach: with Hola's own
     * client token and no Consent-ID. A payment is not covered by the account-information consent, and
     * Hola never holds the PSU's token. OBP-API records the payment as received and answers with a
     * scaRedirect link to the bank's page, where the PSU signs in, checks the payment and authorises it;
     * the page script sends the browser there. TPP-Redirect-URI and TPP-Nok-Redirect-URI tell the bank
     * where to send the PSU back, after an authorisation or a refusal.
     *
     * It lodges a payment in Hola's name, so it is a POST, which the security configuration only
     * accepts with the CSRF token (X-XSRF-TOKEN header matching the XSRF-TOKEN cookie) the page sends;
     * a link or image on another site cannot start one. It also needs a session that has been through
     * a Berlin Group consent flow, the only page that offers the button.
     */
    @PostMapping("/initiate_payment_bg/{creditorIban}/{creditorName}/{debtorIban}/{amount}/{currency}")
    public Object initiatePaymentBerlinGroupUrl(@PathVariable String creditorIban,
                                                @PathVariable String creditorName,
                                                @PathVariable String debtorIban,
                                                @PathVariable String amount,
                                                @PathVariable String currency,
                                                HttpServletRequest httpRequest,
                                                HttpSession session) {
        if (!"BerlinGroup".equalsIgnoreCase(SessionData.getApiStandard(session))
                || SessionData.getConsentId(session) == null || SessionData.getConsentId(session).trim().isEmpty()) {
            java.util.Map<String, Object> refusal = new java.util.LinkedHashMap<>();
            refusal.put("code", HttpStatus.FORBIDDEN.value());
            refusal.put("message", "Start a Berlin Group consent first: payments are made from its page.");
            return ResponseEntity.status(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(refusal);
        }
        HttpHeaders headers = bgPaymentHeaders();
        String returnUri = paymentReturnUri(httpRequest);
        headers.add("TPP-Redirect-URI", returnUri);
        headers.add("TPP-Nok-Redirect-URI", returnUri + "?result=nok");

        SepaCreditTransfersBerlinGroupV13 body =
                new SepaCreditTransfersBerlinGroupV13(
                        new DebtorAccount(debtorIban),
                        new InstructedAmount(currency, amount),
                        new CreditorAccount(creditorIban),
                        creditorName
                        );
        HttpEntity<SepaCreditTransfersBerlinGroupV13> request = new HttpEntity<>(body, headers);
        // Whatever happened to an earlier payment, it is not the one this click is about.
        for (String attribute : new String[]{BG_PAYMENT_ID, BG_PAYMENT_STATUS, BG_PAYMENT_OUTCOME, BG_PAYMENT_ERROR}) {
            session.removeAttribute(attribute);
        }
        try {
            ResponseEntity<HashMap> response = restTemplate.exchange(initiatePaymentBerlinGroupUrl, HttpMethod.POST, request,  HashMap.class);
            Object paymentId = response.getBody() == null ? null : response.getBody().get("paymentId");
            if (paymentId != null) {
                session.setAttribute(BG_PAYMENT_ID, String.valueOf(paymentId));
            }
            return response.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("initiatePaymentBerlinGroup", e);
        }
    }

    /**
     * Where the bank sends the PSU back to, as TPP-Redirect-URI. Hola's address comes from the redirect
     * URI configured for the identity provider in use, which is how the bank already knows Hola; without
     * one, from the request, for a Hola that is reached directly.
     */
    private String paymentReturnUri(HttpServletRequest request) {
        String configured = identityProviders.current().getRedirectUri();
        if (configured != null && !configured.trim().isEmpty()) {
            return java.net.URI.create(configured.trim()).resolve(BG_PAYMENT_RETURN_PATH).toString();
        }
        return org.springframework.web.servlet.support.ServletUriComponentsBuilder
                .fromContextPath(request).path(BG_PAYMENT_RETURN_PATH).build().toUriString();
    }

    /** The TPP's own headers for payment calls: its client token, consumer and the PSU's address. */
    private HttpHeaders bgPaymentHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        String psuIpAddress = psuIpAddress();
        if (psuIpAddress != null) {
            headers.add("PSU-IP-Address", psuIpAddress);
        }
        return headers;
    }

    /**
     * The PSU arrives here from the bank (TPP-Redirect-URI, or TPP-Nok-Redirect-URI with result=nok).
     * Hola reads the payment status with its client token, keeps it in the session and returns to the
     * main page, which shows it. The status, not the address the PSU came back to, says whether the
     * payment went through: ACCP once it is executed, RCVD while it still waits for the PSU.
     */
    @GetMapping(BG_PAYMENT_RETURN_PATH)
    public ResponseEntity<Void> bgPaymentReturn(@RequestParam(value = "result", required = false) String result,
                                                HttpSession session) {
        session.removeAttribute(BG_PAYMENT_STATUS);
        session.removeAttribute(BG_PAYMENT_ERROR);
        session.setAttribute(BG_PAYMENT_OUTCOME, "nok".equals(result) ? "declined" : "authorised");
        String paymentId = (String) session.getAttribute(BG_PAYMENT_ID);
        if (paymentId == null) {
            session.setAttribute(BG_PAYMENT_ERROR, "No payment was initiated in this session.");
        } else {
            try {
                // Built inside the try: this is a browser redirect, so whatever fails, the PSU goes
                // back to the main page, which shows the reason.
                HttpEntity<Void> request = new HttpEntity<>(bgPaymentHeaders());
                ResponseEntity<HashMap> response = restTemplate.exchange(
                        initiatePaymentBerlinGroupUrl + "/" + paymentId + "/status", HttpMethod.GET,
                        request, HashMap.class);
                Object status = response.getBody() == null ? null : response.getBody().get("transactionStatus");
                session.setAttribute(BG_PAYMENT_STATUS, status == null ? null : String.valueOf(status));
            } catch (HttpStatusCodeException e) {
                logger.warn("bgPaymentReturn failed: " + e.getStatusCode() + " " + e.getResponseBodyAsString());
                session.setAttribute(BG_PAYMENT_ERROR, e.getStatusCode().value() + " " + e.getResponseBodyAsString());
            } catch (RuntimeException e) {
                logger.warn("bgPaymentReturn failed", e);
                session.setAttribute(BG_PAYMENT_ERROR, e.getMessage());
            }
        }
        return ResponseEntity.status(HttpStatus.FOUND).location(java.net.URI.create("/main")).build();
    }
    @GetMapping("/transactions_bg/account_id/{accountId}")
    public Object getTransactionsBerlinGroup(@PathVariable String accountId, HttpSession session) {
        HttpEntity<String> entity = new HttpEntity<>(bgConsentHeaders(session));

        try {
            ResponseEntity<HashMap> exchange = restTemplate.exchange(getBerlinGroupTransactionsUrl.replace("ACCOUNT_ID", accountId), HttpMethod.GET, entity,  HashMap.class);
            logger.debug("getTransactionsBerlinGroup status:" + exchange.getStatusCode().toString());
            logger.debug("getTransactionsBerlinGroup body:" + exchange.getBody().toString());
            return exchange.getBody();
        } catch (HttpStatusCodeException e) {
            return passThroughObpError("getTransactionsBerlinGroup", e);
        }
    }


    // Open Bank Project
    //
    // Same three headers as the UK calls above: the consent, the consumer, and Hola's own
    // client-credentials token -- the application's, never the PSU's.
    @GetMapping("/account_obp")
    public Object getAccountsObp(HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        String bankId = SessionData.getBankId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);
        logger.debug("Consent-Id: " + consentId);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getObpAccountsUrl.replace("BANK_ID", bankId), HttpMethod.GET, entity, HashMap.class);
        return exchange.getBody();
    }
    @GetMapping("/account_obp/{bankId}/{accountId}/{viewId}")
    public Object getAccountObp(@PathVariable String bankId, @PathVariable String accountId, @PathVariable String viewId, HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getCoreAccountByIdThroughView
                        .replace("ACCOUNT_ID", accountId)
                        .replace("BANK_ID", bankId)
                        .replace("VIEW_ID", viewId), HttpMethod.GET, entity, HashMap.class);
        return  exchange.getBody();
    }
    @GetMapping("/balances_obp/bank_id/{bankId}/account_id/{accountId}/view_id/{viewId}")
    public Object getBalanceObp(@PathVariable String bankId, @PathVariable String accountId, @PathVariable String viewId, HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getBankAccountBalancesThroughView.replace("ACCOUNT_ID", accountId)
                        .replace("VIEW_ID", viewId)
                        .replace("BANK_ID", bankId), HttpMethod.GET, entity, HashMap.class);
        return exchange.getBody();
    }
    @GetMapping("/transactions_obp/bank_id/{bankId}/account_id/{accountId}/view_id/{viewId}")
    public Object getTransactionsObp(@PathVariable String bankId, @PathVariable String accountId, @PathVariable String viewId, HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getTransactionsForBankAccount.replace("ACCOUNT_ID", accountId)
                        .replace("VIEW_ID", viewId)
                        .replace("BANK_ID", bankId), HttpMethod.GET, entity,  HashMap.class);
        return exchange.getBody();
    }
    
    @GetMapping("/counterparties_obp/bank_id/{bankId}/account_id/{accountId}/view_id/{viewId}")
    public Object getExplicitCounterpartiesForAccountObp(@PathVariable String bankId, @PathVariable String accountId, @PathVariable String viewId, HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getExplicitCounterpartiesForAccount.replace("ACCOUNT_ID", accountId)
                        .replace("VIEW_ID", viewId)
                        .replace("BANK_ID", bankId), HttpMethod.GET, entity,  HashMap.class);
        return exchange.getBody();
    }
    
    @GetMapping("/payment_obp/{bankId}/{accountId}/{viewId}/{couterpartyId}/{currency}/{amount}/{description}/{chargePolicy}/{futureDate}")
    public ResponseEntity<Object> makePaymentObp(@PathVariable String bankId, 
                                 @PathVariable String accountId, 
                                 @PathVariable String viewId, 
                                 @PathVariable String couterpartyId, 
                                 @PathVariable String currency, 
                                 @PathVariable String amount, 
                                 @PathVariable String description, 
                                 @PathVariable String chargePolicy, 
                                 @PathVariable String futureDate, 
                                 HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        PostJsonCreateTransactionRequestCounterparty body = new PostJsonCreateTransactionRequestCounterparty(
                couterpartyId,
                currency,
                amount,
                description,
                chargePolicy,
                futureDate    
        );

        HttpEntity<PostJsonCreateTransactionRequestCounterparty> request = new HttpEntity<>(body, headers);
        String url = makePaymentCouterpartyObp
                .replace("ACCOUNT_ID", accountId)
                .replace("VIEW_ID", viewId)
                .replace("BANK_ID", bankId);

        // Create response headers
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.add("Path-Of-Call", HttpMethod.POST + ": " + url);
        try {
            ResponseEntity<HashMap> response = restTemplate.exchange(
                    url,
                    HttpMethod.POST,
                    request,
                    HashMap.class
            );
            return new ResponseEntity<>(response.getBody(), responseHeaders, response.getStatusCode());
        } catch (HttpStatusCodeException e) {
            return new ResponseEntity<>(e.getResponseBodyAsString(), responseHeaders, e.getStatusCode());
        }
    }    
    @GetMapping("/payment_obp_sepa/{bankId}/{accountId}/{viewId}/{iban}/{currency}/{amount}/{description}/{chargePolicy}/{futureDate}")
    public ResponseEntity<Object> makePaymentSepaObp(@PathVariable String bankId, 
                                 @PathVariable String accountId, 
                                 @PathVariable String viewId, 
                                 @PathVariable String iban, 
                                 @PathVariable String currency, 
                                 @PathVariable String amount, 
                                 @PathVariable String description, 
                                 @PathVariable String chargePolicy, 
                                 @PathVariable String futureDate, 
                                 HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        PostJsonCreateTransactionRequestSepa body = new PostJsonCreateTransactionRequestSepa(
                iban,
                currency,
                amount,
                description,
                chargePolicy,
                futureDate    
        );

        HttpEntity<PostJsonCreateTransactionRequestSepa> request = new HttpEntity<>(body, headers);
        String url = makePaymentSepaObp
                .replace("ACCOUNT_ID", accountId)
                .replace("VIEW_ID", viewId)
                .replace("BANK_ID", bankId);

        // Create response headers
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.add("Path-Of-Call", HttpMethod.POST + ": " + url);
        try {
            ResponseEntity<HashMap> response = restTemplate.exchange(
                    url,
                    HttpMethod.POST,
                    request,
                    HashMap.class
            );
            return new ResponseEntity<>(response.getBody(), responseHeaders, response.getStatusCode());
        } catch (HttpStatusCodeException e) {
            return new ResponseEntity<>(e.getResponseBodyAsString(), responseHeaders, e.getStatusCode());
        }
    }
    @GetMapping("/payment_obp_account/{bankId}/{accountId}/{viewId}/{toBankId}/{toAccountId}/{currency}/{amount}/{description}/{chargePolicy}/{futureDate}")
    public ResponseEntity<Object> makePaymentAccountObp(@PathVariable String bankId,
                                 @PathVariable String accountId,
                                 @PathVariable String viewId,
                                 @PathVariable String toBankId,
                                 @PathVariable String toAccountId,
                                 @PathVariable String currency,
                                 @PathVariable String amount,
                                 @PathVariable String description,
                                 @PathVariable String chargePolicy,
                                 @PathVariable String futureDate,
                                 HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);

        PostJsonCreateTransactionRequestAccount body = new PostJsonCreateTransactionRequestAccount(
                toBankId,
                toAccountId,
                currency,
                amount,
                description,
                chargePolicy,
                futureDate
        );

        HttpEntity<PostJsonCreateTransactionRequestAccount> request = new HttpEntity<>(body, headers);
        String url = makePaymentAccountObp
                .replace("ACCOUNT_ID", accountId)
                .replace("VIEW_ID", viewId)
                .replace("BANK_ID", bankId);

        // Create response headers
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.add("Path-Of-Call", HttpMethod.POST + ": " + url);
        try {
            ResponseEntity<HashMap> response = restTemplate.exchange(
                    url,
                    HttpMethod.POST,
                    request,
                    HashMap.class
            );
            return new ResponseEntity<>(response.getBody(), responseHeaders, response.getStatusCode());
        } catch (HttpStatusCodeException e) {
            return new ResponseEntity<>(e.getResponseBodyAsString(), responseHeaders, e.getStatusCode());
        }
    }

    @GetMapping("/revoke_consent_obp")
    public Object revokeConsentObp(HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        String bankId = SessionData.getBankId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);
        logger.debug("Consent-Id: " + consentId);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(selfRevokeConsentUrl, HttpMethod.DELETE, entity, HashMap.class);
        return exchange.getBody();
    }
    @GetMapping("/mtls_client_cert_info")
    public Object mtlsClientCertificateInfo(HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);
        logger.debug("Consent-Id: " + consentId);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(mtlsClientCertificateInfo, HttpMethod.GET, entity, HashMap.class);
        return exchange.getBody();
    }
    @GetMapping("/consent_info")
    public Object consentInfo(HttpSession session) {
        String consentId = SessionData.getConsentId(session);
        HttpHeaders headers = new HttpHeaders();
        headers.add("Consent-Id", consentId);
        headers.add("Consumer-Key", consumerKey());
        headers.setBearerAuth(clientCredentialsToken());
        HttpEntity<String> entity = new HttpEntity<>(headers);
        logger.debug("Consent-Id: " + consentId);

        ResponseEntity<HashMap> exchange = restTemplate
                .exchange(getConsentByConsentId.replace("CONSENT_ID", consentId), HttpMethod.GET, entity, HashMap.class);
        return exchange.getBody();
    }
    

    @ExceptionHandler
    void handleIllegalArgumentException(Exception e, HttpServletResponse response) throws IOException {
        String errorMsg = e.getMessage().replaceFirst(".*?\\[(.*)\\]", "$1");
        response.getWriter().write(errorMsg);
    }
}
