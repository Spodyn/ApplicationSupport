package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.OutboundAddressPolicy;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSecurity;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSettings;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Method;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.Properties;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.MailAuthenticationException;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/** Universal SMTP transport (Gmail/Workspace, Microsoft 365, Amazon SES or any relay). */
@Component
class SmtpMailTransport implements MailTransport {

    private static final String CONNECT_TIMEOUT_MS = "10000";
    private static final String IO_TIMEOUT_MS = "20000";

    private final OutboundAddressPolicy addresses;

    SmtpMailTransport(OutboundAddressPolicy addresses) {
        this.addresses = addresses;
    }

    @Override
    public String send(MailSettings settings, char[] password, OutgoingMail mail) throws MailTransportException {
        try {
            addresses.requireAllowed(settings.host());
        } catch (UnknownHostException refused) {
            throw new MailTransportException("SMTP_HOST_UNKNOWN", false);
        }
        JavaMailSenderImpl sender = sender(settings, password);
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setFrom(settings.fromName() == null
                    ? new InternetAddress(settings.fromAddress(), true)
                    : new InternetAddress(settings.fromAddress(), settings.fromName(), StandardCharsets.UTF_8.name()));
            if (settings.replyTo() != null) helper.setReplyTo(new InternetAddress(settings.replyTo(), true));
            helper.setTo(new InternetAddress(mail.recipient(), true));
            helper.setSubject(mail.subject());
            helper.setText(mail.text(), mail.html());
            for (var picture : MailTemplates.PICTURES.entrySet()) {
                if (mail.html().contains("cid:" + picture.getKey())) {
                    helper.addInline(picture.getKey(), new ClassPathResource(picture.getValue()));
                }
            }
            // RFC 3834: automatic messages must not trigger auto-replies (or mail loops later).
            message.setHeader("Auto-Submitted", "auto-generated");
            message.setHeader("X-Auto-Response-Suppress", "All");
            // Gmail joins messages with equal subjects and folds repeated text, which would hide a second reset button.
            message.setHeader("X-Entity-Ref-ID", UUID.randomUUID().toString());
            sender.send(message);
            return message.getMessageID();
        } catch (MessagingException | UnsupportedEncodingException exception) {
            throw new MailTransportException("MESSAGE_INVALID", true);
        } catch (MailAuthenticationException exception) {
            throw new MailTransportException("SMTP_AUTH_FAILED", true);
        } catch (MailException exception) {
            throw classify(exception);
        }
    }

    private static JavaMailSenderImpl sender(MailSettings settings, char[] password) {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost(settings.host());
        sender.setPort(settings.port());
        sender.setDefaultEncoding(StandardCharsets.UTF_8.name());
        boolean authenticated = settings.username() != null;
        if (authenticated) {
            sender.setUsername(settings.username());
            sender.setPassword(password == null ? "" : new String(password));
        }
        Properties properties = new Properties();
        properties.put("mail.transport.protocol", settings.security() == MailSecurity.SSL_TLS ? "smtps" : "smtp");
        String prefix = settings.security() == MailSecurity.SSL_TLS ? "mail.smtps." : "mail.smtp.";
        sender.setProtocol(settings.security() == MailSecurity.SSL_TLS ? "smtps" : "smtp");
        properties.put(prefix + "auth", Boolean.toString(authenticated));
        properties.put(prefix + "connectiontimeout", CONNECT_TIMEOUT_MS);
        properties.put(prefix + "timeout", IO_TIMEOUT_MS);
        properties.put(prefix + "writetimeout", IO_TIMEOUT_MS);
        if (settings.security() == MailSecurity.STARTTLS) {
            properties.put("mail.smtp.starttls.enable", "true");
            properties.put("mail.smtp.starttls.required", "true");
        }
        if (settings.security() != MailSecurity.NONE) {
            properties.put(prefix + "ssl.checkserveridentity", "true");
            properties.put(prefix + "ssl.protocols", "TLSv1.2 TLSv1.3");
        }
        sender.setJavaMailProperties(properties);
        return sender;
    }

    static MailTransportException classify(MailException exception) {
        Throwable cause = exception;
        if (exception instanceof MailSendException send && !send.getFailedMessages().isEmpty()) {
            cause = send.getFailedMessages().values().iterator().next();
        }
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof AuthenticationFailedException) return new MailTransportException("SMTP_AUTH_FAILED", true);
            Integer code = returnCode(current);
            if (code != null && code >= 500) {
                return new MailTransportException(current instanceof SendFailedException ? "RECIPIENT_REJECTED" : "SMTP_REJECTED", true);
            }
            if (code != null && code >= 400) return new MailTransportException("SMTP_TEMPORARY_FAILURE", false);
            if (current instanceof UnknownHostException) return new MailTransportException("SMTP_HOST_UNKNOWN", false);
            if (current instanceof SocketTimeoutException) return new MailTransportException("SMTP_TIMEOUT", false);
            if (current instanceof javax.net.ssl.SSLException) return new MailTransportException("SMTP_TLS_FAILED", false);
        }
        return new MailTransportException("SMTP_UNAVAILABLE", false);
    }

    private static Integer returnCode(Throwable throwable) {
        // Angus Mail exposes the SMTP reply code on its provider-specific exception types.
        try {
            Method method = throwable.getClass().getMethod("getReturnCode");
            Object value = method.invoke(throwable);
            return value instanceof Integer number && number > 0 ? number : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }
}
