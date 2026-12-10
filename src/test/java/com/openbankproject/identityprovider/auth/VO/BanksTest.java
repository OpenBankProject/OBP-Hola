package com.openbankproject.identityprovider.auth.VO;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class BanksTest {

    @Test
    @DisplayName("the bank list from OBP-API is offered sorted by full name, ignoring case, then by id")
    void banksAreSorted() throws Exception {
        Banks banks = new ObjectMapper().readValue("{\"banks\":["
                + "{\"id\":\"zeta\",\"short_name\":\"Z\",\"full_name\":\"Zeta Bank\"},"
                + "{\"id\":\"b-2\",\"short_name\":\"A2\",\"full_name\":\"alpha bank\"},"
                + "{\"id\":\"b-1\",\"short_name\":\"A1\",\"full_name\":\"Alpha Bank\"}]}", Banks.class);

        assertThat(banks.getBanks().stream().map(Bank::getId).collect(Collectors.toList()))
                .containsExactly("b-1", "b-2", "zeta");
        Bank first = banks.getBanks().get(0);
        assertThat(first.getShort_name()).isEqualTo("A1");
        assertThat(first.getFull_name()).isEqualTo("Alpha Bank");

        first.setId("x");
        first.setShort_name("X");
        first.setFull_name("X Bank");
        assertThat(first.getId() + first.getShort_name() + first.getFull_name()).isEqualTo("xXX Bank");
    }
}
