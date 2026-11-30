package com.ecommerce.users.validation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContactRulesTest {

    @Test
    void phone() {
        assertThat(ContactRules.isValidPhone(null)).isTrue();
        assertThat(ContactRules.isValidPhone("  ")).isTrue();
        assertThat(ContactRules.isValidPhone("06 12 34 56 78")).isTrue();
        assertThat(ContactRules.isValidPhone("+33 6.12.34.56.78")).isTrue();
        assertThat(ContactRules.isValidPhone("(04) 67-00-00-00")).isTrue();
        assertThat(ContactRules.isValidPhone("abc")).isFalse();
        assertThat(ContactRules.isValidPhone("06 12 34")).isFalse();
        assertThat(ContactRules.isValidPhone("0612345678 poste 2")).isFalse();
        assertThat(ContactRules.isValidPhone("1234567890123456")).isFalse();
    }

    @Test
    void zipCode() {
        assertThat(ContactRules.isValidZipCode("34090", "France")).isTrue();
        assertThat(ContactRules.isValidZipCode(" 34090 ", " france ")).isTrue();
        assertThat(ContactRules.isValidZipCode("3400", "France")).isFalse();
        assertThat(ContactRules.isValidZipCode("3400A", "FR")).isFalse();
        assertThat(ContactRules.isValidZipCode("1000", "Belgique")).isTrue();
        assertThat(ContactRules.isValidZipCode("SW1A 1AA", "Royaume-Uni")).isTrue();
        assertThat(ContactRules.isValidZipCode("1", "Belgique")).isFalse();
        assertThat(ContactRules.isValidZipCode("", "France")).isFalse();
    }
}
