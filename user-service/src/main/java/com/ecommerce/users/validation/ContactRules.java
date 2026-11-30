package com.ecommerce.users.validation;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Les regles de saisie d'un telephone et d'un code postal, partagees par le profil client, le carnet
 * d'adresses et les Paramètres de la boutique. L'appli mobile applique les memes avant d'envoyer.
 */
public final class ContactRules {

    private static final Pattern PHONE_CHARACTERS = Pattern.compile("^\\+?[0-9 .()-]+$");
    private static final Pattern FRENCH_ZIP = Pattern.compile("^[0-9]{5}$");
    private static final Pattern OTHER_ZIP = Pattern.compile("^[A-Za-z0-9 -]{2,10}$");

    private ContactRules() {
    }

    /** Vide accepte (champ facultatif) ; sinon chiffres, espaces, points, tirets, parentheses, un « + » devant, 8 a 15 chiffres. */
    public static boolean isValidPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return true;
        }
        String trimmed = phone.trim();
        if (!PHONE_CHARACTERS.matcher(trimmed).matches()) {
            return false;
        }
        long digits = trimmed.chars().filter(Character::isDigit).count();
        return digits >= 8 && digits <= 15;
    }

    /** En France 5 chiffres ; ailleurs 2 a 10 lettres, chiffres, espaces ou tirets. */
    public static boolean isValidZipCode(String zipCode, String country) {
        if (zipCode == null || zipCode.isBlank()) {
            return false;
        }
        String zip = zipCode.trim();
        return isFrance(country) ? FRENCH_ZIP.matcher(zip).matches() : OTHER_ZIP.matcher(zip).matches();
    }

    private static boolean isFrance(String country) {
        if (country == null) {
            return false;
        }
        String normalized = country.trim().toLowerCase(Locale.ROOT);
        return normalized.equals("france") || normalized.equals("fr");
    }
}
