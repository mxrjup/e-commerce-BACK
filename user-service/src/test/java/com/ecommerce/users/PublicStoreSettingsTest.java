package com.ecommerce.users;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Les reglages publics de la boutique se lisent sans compte (l'appli, order-service pour les frais de port) ;
 * les modifier reste reserve au back-office.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PublicStoreSettingsTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private JwtDecoder jwtDecoder;

    @Test
    void readsTheShippingSettingsWithoutAToken() throws Exception {
        mockMvc.perform(get("/api/v1/store-settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.standardShippingFee").exists())
                .andExpect(jsonPath("$.minimumOrderAmount").exists());
    }

    @Test
    void stillNeedsATokenToChangeThem() throws Exception {
        mockMvc.perform(put("/api/admin/store-settings").contentType("application/json").content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
