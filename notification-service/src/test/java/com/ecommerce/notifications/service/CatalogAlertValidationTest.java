package com.ecommerce.notifications.service;

import com.ecommerce.common.exception.ResourceNotFoundException;
import com.ecommerce.notifications.client.CatalogVariantLookup;
import com.ecommerce.notifications.dto.CatalogAlertResponseDto;
import com.ecommerce.notifications.dto.CreateCatalogAlertRequestDto;
import com.ecommerce.notifications.entity.CatalogAlertSubscription;
import com.ecommerce.notifications.entity.CatalogAlertType;
import com.ecommerce.notifications.repository.CatalogAlertSubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Audit A-18 : une alerte ne vise qu'une variante connue, et garde le nom, le lien et la TVA du catalogue. */
@ExtendWith(MockitoExtension.class)
class CatalogAlertValidationTest {

    @Mock CatalogAlertSubscriptionRepository alertRepository;
    @Mock CatalogVariantLookup catalogVariantLookup;
    @InjectMocks CatalogAlertService service;

    private static CreateCatalogAlertRequestDto request(long variantId) {
        CreateCatalogAlertRequestDto request = new CreateCatalogAlertRequestDto();
        request.setVariantId(variantId);
        request.setAlertType(CatalogAlertType.BACK_IN_STOCK);
        request.setProductName("Cliquez ici http://phishing.example");
        request.setProductSlug("faux-produit");
        request.setVatRate(new BigDecimal("5.5"));
        return request;
    }

    @Test
    void refusesAnUnknownVariant() {
        when(catalogVariantLookup.find(999999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createAlert("sub-1", request(999999L)))
                .isInstanceOf(ResourceNotFoundException.class);
        verify(alertRepository, never()).save(any());
    }

    @Test
    void keepsTheCatalogDataNotTheClientOnes() {
        when(catalogVariantLookup.find(11L)).thenReturn(Optional.of(
                new CatalogVariantLookup.VariantInfo(6L, "logitech-g502-x", "Logitech G502 X - Noir", new BigDecimal("20.00"))));
        when(alertRepository.save(any())).thenAnswer(call -> call.getArgument(0, CatalogAlertSubscription.class));

        CatalogAlertResponseDto alert = service.createAlert("sub-1", request(11L));

        assertThat(alert.getProductName()).isEqualTo("Logitech G502 X - Noir");
        assertThat(alert.getProductSlug()).isEqualTo("logitech-g502-x");
        assertThat(alert.getVatRate()).isEqualByComparingTo("20.00");
    }
}
