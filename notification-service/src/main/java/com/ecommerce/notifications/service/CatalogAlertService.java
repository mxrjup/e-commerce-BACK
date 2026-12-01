package com.ecommerce.notifications.service;

import com.ecommerce.notifications.client.CatalogVariantLookup;

import com.ecommerce.common.event.BackInStockEvent;
import com.ecommerce.common.event.PriceDroppedEvent;
import com.ecommerce.common.exception.BadRequestException;
import com.ecommerce.common.exception.ConflictException;
import com.ecommerce.common.exception.ResourceNotFoundException;
import com.ecommerce.common.kafka.KafkaTopics;
import com.ecommerce.notifications.dto.CatalogAlertResponseDto;
import com.ecommerce.notifications.dto.CreateCatalogAlertRequestDto;
import com.ecommerce.notifications.dto.UpdateCatalogAlertRequestDto;
import com.ecommerce.notifications.entity.CatalogAlertSubscription;
import com.ecommerce.notifications.entity.CatalogAlertType;
import com.ecommerce.notifications.entity.Notification;
import com.ecommerce.notifications.entity.NotificationType;
import com.ecommerce.notifications.entity.ProcessedKafkaEvent;
import com.ecommerce.notifications.repository.CatalogAlertSubscriptionRepository;
import com.ecommerce.notifications.repository.NotificationRepository;
import com.ecommerce.notifications.repository.ProcessedKafkaEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.ApplicationEventPublisher;
import com.ecommerce.notifications.event.PushNotificationRequestedEvent;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class CatalogAlertService {

    private final CatalogAlertSubscriptionRepository alertRepository;
    private final NotificationRepository notificationRepository;
    private final ProcessedKafkaEventRepository processedKafkaEventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final CatalogVariantLookup catalogVariantLookup;

    @Transactional
    public CatalogAlertResponseDto createAlert(String recipientId, CreateCatalogAlertRequestDto request) {
        validateTargetPriceForType(request.getAlertType(), request.getTargetPriceExclTax() != null);
        // Audit A-18 : la variante doit exister, et le nom, le lien et la TVA viennent du catalogue, pas du client.
        CatalogVariantLookup.VariantInfo variant = catalogVariantLookup.find(request.getVariantId())
                .orElseThrow(() -> new ResourceNotFoundException("Variant not found: " + request.getVariantId()));
        request.setProductId(variant.productId());
        request.setProductName(variant.designation());
        request.setProductSlug(variant.productSlug());
        request.setVatRate(variant.vatRate());

        CatalogAlertSubscription existing = alertRepository
                .findByRecipientIdAndVariantIdAndAlertType(recipientId, request.getVariantId(), request.getAlertType())
                .orElse(null);

        if (existing != null) {
            if (existing.isActive()) {
                throw new ConflictException("An active alert already exists for this variant and alert type");
            }
            existing.setProductId(request.getProductId() != null ? request.getProductId() : existing.getProductId());
            existing.setTargetPriceExclTax(request.getTargetPriceExclTax());
            if (request.getProductName() != null) existing.setProductName(request.getProductName());
            if (request.getProductSlug() != null) existing.setProductSlug(request.getProductSlug());
            if (request.getVatRate() != null) existing.setVatRate(request.getVatRate());
            existing.setActive(true);
            existing.setTriggeredAt(null);
            return mapToDto(alertRepository.save(existing));
        }

        CatalogAlertSubscription created = CatalogAlertSubscription.builder()
                .recipientId(recipientId)
                .productId(request.getProductId())
                .variantId(request.getVariantId())
                .alertType(request.getAlertType())
                .targetPriceExclTax(request.getTargetPriceExclTax())
                .productName(request.getProductName())
                .productSlug(request.getProductSlug())
                .vatRate(request.getVatRate())
                .active(true)
                .build();

        return mapToDto(alertRepository.save(created));
    }

    @Transactional(readOnly = true)
    public List<CatalogAlertResponseDto> getUserAlerts(String recipientId, boolean activeOnly) {
        List<CatalogAlertSubscription> alerts = activeOnly
                ? alertRepository.findByRecipientIdAndActiveTrueOrderByCreatedAtDesc(recipientId)
                : alertRepository.findByRecipientIdOrderByCreatedAtDesc(recipientId);

        return alerts.stream().map(this::mapToDto).toList();
    }

    @Transactional(readOnly = true)
    public CatalogAlertResponseDto getUserAlert(Long alertId, String recipientId) {
        return mapToDto(findOwnedAlert(alertId, recipientId));
    }

    @Transactional
    public CatalogAlertResponseDto updateAlert(Long alertId, String recipientId, UpdateCatalogAlertRequestDto request) {
        CatalogAlertSubscription alert = findOwnedAlert(alertId, recipientId);

        if (request.getTargetPriceExclTax() != null) {
            validateTargetPriceForType(alert.getAlertType(), true);
            alert.setTargetPriceExclTax(request.getTargetPriceExclTax());
        }
        if (request.getActive() != null) {
            alert.setActive(request.getActive());
            if (request.getActive()) {
                alert.setTriggeredAt(null);
            }
        }

        return mapToDto(alertRepository.save(alert));
    }

    @Transactional
    public void deleteAlert(Long alertId, String recipientId) {
        CatalogAlertSubscription alert = findOwnedAlert(alertId, recipientId);
        alertRepository.delete(alert);
    }

    @Transactional
    public int handlePriceDropped(PriceDroppedEvent event) {
        if (processedKafkaEventRepository.existsById(event.eventId())) {
            log.debug("PriceDroppedEvent déjà traité (eventId={}), ignoré.", event.eventId());
            return 0;
        }

        List<CatalogAlertSubscription> subscriptions = alertRepository
                .findByVariantIdAndAlertTypeAndActiveTrue(event.variantId(), CatalogAlertType.PRICE_DROP);

        int notifiedCount = 0;
        Instant now = Instant.now();
        NumberFormat currencyFormat = NumberFormat.getCurrencyInstance(Locale.FRANCE);

        for (CatalogAlertSubscription subscription : subscriptions) {
            if (subscription.getTargetPriceExclTax() != null
                    && event.newUnitPriceExclTax().compareTo(subscription.getTargetPriceExclTax()) > 0) {
                continue;
            }

            String name = firstNonNull(event.productName(), subscription.getProductName());
            BigDecimal vatRate = firstNonNull(event.vatRate(), subscription.getVatRate());
            String title = name != null ? "Baisse de prix : " + name : "Baisse de prix sur un produit suivi";
            String message = priceDropMessage(name, event.previousUnitPriceExclTax(),
                    event.newUnitPriceExclTax(), vatRate, currencyFormat);

            Notification saved = notificationRepository.save(
                    Notification.builder()
                            .recipientId(subscription.getRecipientId())
                            .type(NotificationType.VARIANT_ALERT)
                            .title(title)
                            .message(message)
                            .productSlug(firstNonNull(event.productSlug(), subscription.getProductSlug()))
                            .variantId(event.variantId())
                            .read(false)
                            .build()
            );

            subscription.setActive(false);
            subscription.setTriggeredAt(now);
            alertRepository.save(subscription);

            Long effectiveProductId = event.productId() != null ? event.productId() : subscription.getProductId();
            eventPublisher.publishEvent(new PushNotificationRequestedEvent(
                    subscription.getRecipientId(),
                    title,
                    message,
                    buildAlertPushData(saved.getId(), effectiveProductId, event.variantId())
            ));
            notifiedCount++;
        }

        processedKafkaEventRepository.save(
                ProcessedKafkaEvent.builder()
                        .eventId(event.eventId())
                        .topic(KafkaTopics.CATALOG_EVENTS)
                        .processedAt(now)
                        .build()
        );

        return notifiedCount;
    }

    @Transactional
    public int handleBackInStock(BackInStockEvent event) {
        if (processedKafkaEventRepository.existsById(event.eventId())) {
            log.debug("BackInStockEvent déjà traité (eventId={}), ignoré.", event.eventId());
            return 0;
        }

        List<CatalogAlertSubscription> subscriptions = alertRepository
                .findByVariantIdAndAlertTypeAndActiveTrue(event.variantId(), CatalogAlertType.BACK_IN_STOCK);

        int notifiedCount = 0;
        Instant now = Instant.now();

        for (CatalogAlertSubscription subscription : subscriptions) {
            String name = firstNonNull(event.productName(), subscription.getProductName());
            String title = name != null ? "De nouveau en stock : " + name : "Produit de nouveau en stock";
            String message = name != null
                    ? name + " est de nouveau disponible. Commandez-le avant qu'il ne reparte."
                    : "Un produit que vous suivez est de nouveau disponible en stock.";

            Notification saved = notificationRepository.save(
                    Notification.builder()
                            .recipientId(subscription.getRecipientId())
                            .type(NotificationType.VARIANT_ALERT)
                            .title(title)
                            .message(message)
                            .productSlug(firstNonNull(event.productSlug(), subscription.getProductSlug()))
                            .variantId(event.variantId())
                            .read(false)
                            .build()
            );

            subscription.setActive(false);
            subscription.setTriggeredAt(now);
            alertRepository.save(subscription);

            Long effectiveProductId = event.productId() != null ? event.productId() : subscription.getProductId();
            eventPublisher.publishEvent(new PushNotificationRequestedEvent(
                    subscription.getRecipientId(),
                    title,
                    message,
                    buildAlertPushData(saved.getId(), effectiveProductId, event.variantId())
            ));
            notifiedCount++;
        }

        processedKafkaEventRepository.save(
                ProcessedKafkaEvent.builder()
                        .eventId(event.eventId())
                        .topic(KafkaTopics.CATALOG_EVENTS)
                        .processedAt(now)
                        .build()
        );

        return notifiedCount;
    }

    /**
     * With the VAT rate, the prices the customer sees everywhere: taxes included.
     * Without it (an alert or an event from before v1.2.0), excluding taxes as before.
     */
    static String priceDropMessage(String name, BigDecimal previousExclTax, BigDecimal nowExclTax,
                                   BigDecimal vatRate, NumberFormat currencyFormat) {
        String subject = name != null ? name : "Le prix d'un produit que vous suivez";
        String verb = " est passé de ";
        if (vatRate == null) {
            return subject + verb + currencyFormat.format(previousExclTax) + " HT à "
                    + currencyFormat.format(nowExclTax) + " HT.";
        }
        return subject + verb + currencyFormat.format(inclTax(previousExclTax, vatRate)) + " à "
                + currencyFormat.format(inclTax(nowExclTax, vatRate)) + " TTC.";
    }

    private static BigDecimal inclTax(BigDecimal exclTax, BigDecimal vatRate) {
        return exclTax.multiply(BigDecimal.ONE.add(vatRate.movePointLeft(2))).setScale(2, RoundingMode.HALF_UP);
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    private Map<String, Object> buildAlertPushData(Long notificationId, Long productId, Long variantId) {
        Map<String, Object> data = new HashMap<>();
        if (notificationId != null) {
            data.put("notificationId", notificationId);
        }
        data.put("type", NotificationType.VARIANT_ALERT.name());
        if (productId != null) {
            data.put("productId", productId);
        }
        if (variantId != null) {
            data.put("variantId", variantId);
        }
        return data;
    }

    private CatalogAlertSubscription findOwnedAlert(Long alertId, String recipientId) {
        return alertRepository.findByIdAndRecipientId(alertId, recipientId)
                .orElseThrow(() -> new ResourceNotFoundException("Catalog alert not found: " + alertId));
    }

    private static void validateTargetPriceForType(CatalogAlertType type, boolean hasTargetPrice) {
        if (hasTargetPrice && type != CatalogAlertType.PRICE_DROP) {
            throw new BadRequestException("targetPriceExclTax is only supported for PRICE_DROP alerts");
        }
    }

    private CatalogAlertResponseDto mapToDto(CatalogAlertSubscription alert) {
        return CatalogAlertResponseDto.builder()
                .id(alert.getId())
                .productId(alert.getProductId())
                .variantId(alert.getVariantId())
                .alertType(alert.getAlertType())
                .targetPriceExclTax(alert.getTargetPriceExclTax())
                .productName(alert.getProductName())
                .productSlug(alert.getProductSlug())
                .vatRate(alert.getVatRate())
                .active(alert.isActive())
                .triggeredAt(alert.getTriggeredAt())
                .createdAt(alert.getCreatedAt())
                .build();
    }
}