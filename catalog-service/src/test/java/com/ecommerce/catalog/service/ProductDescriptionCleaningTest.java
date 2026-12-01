package com.ecommerce.catalog.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Audit A-17 : la description HTML est nettoyée à l'écriture. */
class ProductDescriptionCleaningTest {

    @Test
    void keepsFormattingAndRemovesScripts() {
        String cleaned = AdminProductService.cleanHtml(
                "<p>Souris <strong>légère</strong></p><script>alert(1)</script>"
                        + "<img src=x onerror=alert(1)><a href=\"javascript:alert(1)\">piège</a>"
                        + "<ul><li>Bluetooth</li></ul><a href=\"https://www.logitech.com\">site</a>");

        assertThat(cleaned).contains("<p>Souris <strong>légère</strong></p>", "<ul><li>Bluetooth</li></ul>",
                "<a href=\"https://www.logitech.com\">site</a>");
        assertThat(cleaned).doesNotContain("script", "onerror", "javascript:");
    }

    @Test
    void anEmptyResultBecomesNull() {
        assertThat(AdminProductService.cleanHtml("<script>alert(1)</script>")).isNull();
    }
}
