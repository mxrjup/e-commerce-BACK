package com.ecommerce.users.dto;

import jakarta.validation.constraints.AssertTrue;

import com.fasterxml.jackson.annotation.JsonIgnore;

import com.ecommerce.users.validation.ContactRules;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class UserProfileUpdateRequestDto {
    @NotBlank(message = "First name is required")
    @Size(max = 100, message = "firstName : 100 caractères au plus.")
    private String firstName;

    @NotBlank(message = "Last name is required")
    @Size(max = 100, message = "lastName : 100 caractères au plus.")
    private String lastName;

    @Size(max = 30, message = "phone : 30 caractères au plus.")

    private String phone;

    @JsonIgnore
    @AssertTrue(message = "Le téléphone n'est pas valide : 8 à 15 chiffres, avec espaces, points ou tirets.")
    public boolean isPhoneValid() {
        return ContactRules.isValidPhone(phone);
    }
}
