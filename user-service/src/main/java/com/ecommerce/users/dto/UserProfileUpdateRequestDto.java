package com.ecommerce.users.dto;

import jakarta.validation.constraints.AssertTrue;

import com.fasterxml.jackson.annotation.JsonIgnore;

import com.ecommerce.users.validation.ContactRules;

import jakarta.validation.constraints.NotBlank;
import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class UserProfileUpdateRequestDto {
    @NotBlank(message = "First name is required")
    private String firstName;

    @NotBlank(message = "Last name is required")
    private String lastName;

    private String phone;

    @JsonIgnore
    @AssertTrue(message = "Le téléphone n'est pas valide : 8 à 15 chiffres, avec espaces, points ou tirets.")
    public boolean isPhoneValid() {
        return ContactRules.isValidPhone(phone);
    }
}
