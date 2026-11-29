package com.ecommerce.order.dto;

import com.ecommerce.order.entity.OrderStatus;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Ce qu'un collaborateur change sur une commande payee : l'expedier (avec transporteur et numero
 * de suivi, sauf en retrait en magasin), puis la marquer livree.
 */
public record AdminOrderStatusRequest(
    @NotNull(message = "Le statut est obligatoire.") OrderStatus status,
    @Size(max = 100, message = "Le transporteur fait 100 caractères au plus.") String carrier,
    @Size(max = 100, message = "Le numéro de suivi fait 100 caractères au plus.") String trackingNumber
) {
}
