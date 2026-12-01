package com.ecommerce.users.dto;

import jakarta.validation.constraints.AssertTrue;

import com.fasterxml.jackson.annotation.JsonIgnore;

import com.ecommerce.users.validation.ContactRules;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.extern.jackson.Jacksonized;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
@Jacksonized
public class AddressRequestDto {
    @Size(max = 100, message = "label : 100 caractères au plus.")
    private String label;

    @NotBlank(message = "Recipient is required")
    @Size(max = 255, message = "recipient : 255 caractères au plus.")
    private String recipient;

    @NotBlank(message = "Street is required")
    @Size(max = 255, message = "street : 255 caractères au plus.")
    private String street;

    @Size(max = 255, message = "complement : 255 caractères au plus.")

    private String complement;

    @NotBlank(message = "Zip code is required")
    @Size(max = 20, message = "zipCode : 20 caractères au plus.")
    private String zipCode;

    @NotBlank(message = "City is required")
    @Size(max = 255, message = "city : 255 caractères au plus.")
    private String city;

    @NotBlank(message = "Country is required")
    @Size(max = 100, message = "country : 100 caractères au plus.")
    private String country;

    private boolean isDefault;

    @JsonIgnore
    @AssertTrue(message = "Le code postal n'est pas valide : 5 chiffres en France.")
    public boolean isZipCodeValid() {
        // Vide : deja signale par @NotBlank, pas de second message.
        return zipCode == null || zipCode.isBlank() || ContactRules.isValidZipCode(zipCode, country);
    }
}
