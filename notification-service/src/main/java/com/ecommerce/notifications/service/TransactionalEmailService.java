package com.ecommerce.notifications.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.thymeleaf.context.Context;
import org.thymeleaf.spring6.SpringTemplateEngine;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransactionalEmailService {

    private final ObjectProvider<JavaMailSender> mailSenderProvider;
    private final SpringTemplateEngine templateEngine;

    @Value("${app.mail.enabled:true}")
    private boolean mailEnabled;

    @Value("${app.mail.from:no-reply@ecommerce.local}")
    private String fromAddress;

    @Value("${app.mail.attempts:3}")
    private int mailAttempts = 3;

    @Value("${app.mail.retry-delay-ms:5000}")
    private long retryDelayMs = 5000;

    public void sendOrderConfirmation(String toEmail, String firstName, String orderNumber, BigDecimal totalInclTax) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("firstName", defaultName(firstName));
        variables.put("orderNumber", orderNumber);
        variables.put("formattedAmount", totalInclTax != null
                ? NumberFormat.getCurrencyInstance(Locale.FRANCE).format(totalInclTax)
                : null);

        sendTemplatedEmail(
                toEmail,
                "Confirmation de votre commande " + orderNumber,
                "email/order-confirmation",
                variables
        );
    }

    public void sendOrderShipped(String toEmail, String firstName, String orderNumber) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("firstName", defaultName(firstName));
        variables.put("orderNumber", orderNumber);

        sendTemplatedEmail(
                toEmail,
                "Votre commande " + orderNumber + " a été expédiée",
                "email/order-shipped",
                variables
        );
    }

    public void sendSupportAdminReply(String toEmail, String firstName, Long ticketId, String ticketSubject) {
        Map<String, Object> variables = new HashMap<>();
        variables.put("firstName", defaultName(firstName));
        variables.put("ticketId", ticketId);
        variables.put("ticketSubject", ticketSubject);

        sendTemplatedEmail(
                toEmail,
                "Nouvelle réponse concernant votre demande SAV #" + ticketId,
                "email/support-reply",
                variables
        );
    }

    public void sendTemplatedEmail(
            String toEmail,
            String subject,
            String templateName,
            Map<String, Object> variables) {
        if (!mailEnabled) {
            log.debug("Envoi d'email désactivé (app.mail.enabled=false) : template={}, to={}", templateName, toEmail);
            return;
        }
        if (toEmail == null || toEmail.isBlank()) {
            log.warn("Impossible d'envoyer l'email '{}' : adresse destinataire manquante.", subject);
            return;
        }

        JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
        if (mailSender == null) {
            log.warn("Aucun bean JavaMailSender configuré (spring.mail.host manquant) : email '{}' non envoyé.", subject);
            return;
        }

        try {
            Context context = new Context(Locale.FRANCE);
            context.setVariables(variables);
            String htmlContent = templateEngine.process(templateName, context);

            MimeMessage mimeMessage = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(
                    mimeMessage,
                    MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                    StandardCharsets.UTF_8.name()
            );
            helper.setFrom(fromAddress);
            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(htmlContent, true);

            sendWithRetries(mailSender, mimeMessage, templateName);
            log.info("Email transactionnel envoyé : template={}, to={}, subject={}", templateName, toEmail, subject);
        } catch (MessagingException | RuntimeException e) {
            log.error("Échec de l'envoi de l'email transactionnel (template={}, to={}) : {}",
                    templateName, toEmail, e.getMessage());
        }
    }

    /**
     * Audit A-12 : le serveur SMTP est parfois injoignable quelques secondes ; on retente avant d'abandonner.
     * Appelé depuis un thread @Async : l'attente ne bloque pas la requête du client.
     */
    private void sendWithRetries(JavaMailSender mailSender, MimeMessage message, String templateName) {
        int attempts = Math.max(1, mailAttempts);
        for (int attempt = 1; ; attempt++) {
            try {
                mailSender.send(message);
                return;
            } catch (RuntimeException e) {
                if (attempt >= attempts) {
                    throw e;
                }
                log.warn("Envoi de l'email '{}' échoué (essai {}/{}) : {}, nouvel essai dans {} ms",
                        templateName, attempt, attempts, e.getMessage(), retryDelayMs * attempt);
                try {
                    Thread.sleep(retryDelayMs * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
    }

    private String defaultName(String firstName) {
        return (firstName != null && !firstName.isBlank()) ? firstName : "Client";
    }
}