package com.ecommerce.users.dto;

import jakarta.validation.constraints.AssertTrue;

import com.fasterxml.jackson.annotation.JsonIgnore;

import com.ecommerce.users.validation.ContactRules;

import jakarta.validation.constraints.NotBlank;
import lombok.extern.jackson.Jacksonized;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Jacksonized
public class AddressRequestDto {
    private String label;

    @NotBlank(message = "Recipient is required")
    private String recipient;

    @NotBlank(message = "Street is required")
    private String street;

    private String complement;

    @NotBlank(message = "Zip code is required")
    private String zipCode;

    @NotBlank(message = "City is required")
    private String city;

    @NotBlank(message = "Country is required")
    private String country;

    private boolean isDefault;

    @JsonIgnore
    @AssertTrue(message = "Le code postal n'est pas valide : 5 chiffres en France.")
    public boolean isZipCodeValid() {
        // Vide : deja signale par @NotBlank, pas de second message.
        return zipCode == null || zipCode.isBlank() || ContactRules.isValidZipCode(zipCode, country);
    }
}
