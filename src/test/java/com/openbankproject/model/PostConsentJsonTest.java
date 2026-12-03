package com.openbankproject.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The Berlin Group consent body: one access list per permission ticked, each naming every IBAN. */
class PostConsentJsonTest {

    private static final String[] IBANS = {"DE89370400440532013000", "DE02120300000000202051"};
    private final ObjectMapper json = new ObjectMapper();

    private JsonNode body(String... scopes) {
        return json.valueToTree(new PostConsentJson(scopes, IBANS, true, "2027-01-31", 4, false));
    }

    @Test
    @DisplayName("all three permissions give accounts, balances and transactions for every IBAN")
    void allPermissions() {
        JsonNode body = body("ReadAccountsBerlinGroup", "ReadBalancesBerlinGroup", "ReadTransactionsBerlinGroup");
        for (String list : new String[]{"accounts", "balances", "transactions"}) {
            assertThat(body.at("/access/" + list).size()).as(list).isEqualTo(2);
            assertThat(body.at("/access/" + list + "/1/iban").asText()).isEqualTo(IBANS[1]);
        }
        assertThat(body.get("recurringIndicator").asBoolean()).isTrue();
        assertThat(body.get("validUntil").asText()).isEqualTo("2027-01-31");
        assertThat(body.get("frequencyPerDay").asInt()).isEqualTo(4);
        assertThat(body.get("combinedServiceIndicator").asBoolean()).isFalse();
    }

    @Test
    @DisplayName("a permission not ticked leaves its list out of the body altogether")
    void onlyTheTickedPermissions() {
        JsonNode balancesOnly = body("ReadBalancesBerlinGroup");
        assertThat(balancesOnly.at("/access/balances").size()).isEqualTo(2);
        assertThat(balancesOnly.get("access").has("accounts")).isFalse();
        assertThat(balancesOnly.get("access").has("transactions")).isFalse();

        JsonNode transactionsOnly = body("ReadTransactionsBerlinGroup");
        assertThat(transactionsOnly.at("/access/transactions/0/iban").asText()).isEqualTo(IBANS[0]);
        assertThat(transactionsOnly.get("access").has("accounts")).isFalse();
        assertThat(transactionsOnly.get("access").has("balances")).isFalse();

        JsonNode accountsAndTransactions = body("ReadAccountsBerlinGroup", "ReadTransactionsBerlinGroup");
        assertThat(accountsAndTransactions.get("access").has("balances")).isFalse();
        assertThat(accountsAndTransactions.at("/access/transactions").size()).isEqualTo(2);

        assertThat(body("openid").get("access").isNull()).isTrue();
    }

    @Test
    @DisplayName("the setters change what is sent")
    void setters() {
        PostConsentJson consent = new PostConsentJson(new String[]{"ReadAccountsBerlinGroup"}, IBANS, false, "2027-01-31", 1, false);
        consent.setRecurringIndicator(true);
        consent.setValidUntil("2028-01-01");
        consent.setFrequencyPerDay(2);
        consent.setCombinedServiceIndicator(true);
        consent.getAccess().setAccounts(null);
        consent.getAccess().setBalances(consent.getAccess().getBalances());
        consent.getAccess().setTransactions(null);
        consent.setAccess(consent.getAccess());
        JsonNode body = json.valueToTree(consent);
        assertThat(body.get("recurringIndicator").asBoolean()).isTrue();
        assertThat(body.get("validUntil").asText()).isEqualTo("2028-01-01");
        assertThat(body.get("frequencyPerDay").asInt()).isEqualTo(2);
        assertThat(body.get("combinedServiceIndicator").asBoolean()).isTrue();
        assertThat(body.get("access").size()).isZero();
    }
}
