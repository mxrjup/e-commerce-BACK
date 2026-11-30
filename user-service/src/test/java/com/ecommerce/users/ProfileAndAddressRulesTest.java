package com.ecommerce.users;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Bugs 1, 2 et 4 du test final, de bout en bout : HTTP, validation, service et base.
 */
@SpringBootTest
class ProfileAndAddressRulesTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper json;

    @MockBean
    private JwtDecoder jwtDecoder;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .defaultRequest(get("/").with(jwt().jwt(token -> token
                        .subject("final-test-" + System.nanoTime())
                        .claim("email", "final-test-" + System.nanoTime() + "@shop.test"))))
                .build();
    }

    @Test
    void refusesAPhoneThatIsNotOneAndKeepsAValidOne() throws Exception {
        mvc.perform(put("/api/v1/users/me").contentType(APPLICATION_JSON)
                        .content("{\"firstName\":\"Camille\",\"lastName\":\"Durand\",\"phone\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details", hasItem(org.hamcrest.Matchers.containsString("téléphone"))));

        mvc.perform(put("/api/v1/users/me").contentType(APPLICATION_JSON)
                        .content("{\"firstName\":\"Camille\",\"lastName\":\"Durand\",\"phone\":\"06 12 34 56 78\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.phone").value("06 12 34 56 78"));
    }

    @Test
    void refusesAFrenchPostalCodeWithoutFiveDigits() throws Exception {
        mvc.perform(post("/api/v1/addresses").contentType(APPLICATION_JSON).content(address("3400", "France", false)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details", hasItem(org.hamcrest.Matchers.containsString("5 chiffres"))));
        mvc.perform(post("/api/v1/addresses").contentType(APPLICATION_JSON).content(address("1000", "Belgique", false)))
                .andExpect(status().isCreated());
    }

    @Test
    void deletingTheDefaultAddressPromotesTheOldestRemainingOne() throws Exception {
        long home = create(address("34000", "France", true));
        long work = create(address("34090", "France", false));
        long parents = create(address("75001", "France", false));

        mvc.perform(delete("/api/v1/addresses/" + home)).andExpect(status().is2xxSuccessful());

        JsonNode left = json.readTree(mvc.perform(get("/api/v1/addresses"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(left).hasSize(2);
        for (JsonNode address : left) {
            // Lombok expose « default » pour un booleen isDefault ; l'appli lit les deux noms.
            JsonNode flag = address.has("isDefault") ? address.get("isDefault") : address.get("default");
            assertThat(flag.asBoolean()).isEqualTo(address.get("id").asLong() == work);
        }
        assertThat(parents).isGreaterThan(work);
    }

    @Test
    void audit_A10_tooLongFieldsAndUnknownSortGive400NotA500() throws Exception {
        mvc.perform(put("/api/v1/users/me").contentType(APPLICATION_JSON)
                        .content("{\"firstName\":\"" + "a".repeat(10_000) + "\",\"lastName\":\"Durand\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/addresses").contentType(APPLICATION_JSON)
                        .content(address("34000", "France", false).replace("Montpellier", "x".repeat(300))))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").param("sort", "password"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/admin/users").param("sort", "email"))
                .andExpect(status().isOk());
    }

    private long create(String body) throws Exception {
        String created = mvc.perform(post("/api/v1/addresses").contentType(APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(created).get("id").asLong();
    }

    private static String address(String zip, String country, boolean isDefault) {
        return """
                {"label":"Maison","recipient":"Camille Durand","street":"1 rue de l'Essai",
                 "zipCode":"%s","city":"Montpellier","country":"%s","isDefault":%s}
                """.formatted(zip, country, isDefault);
    }
}
