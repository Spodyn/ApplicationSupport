package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.OutboundAddressPolicy;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Security;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.lang.reflect.Method;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import javax.net.ssl.SSLException;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/** SMTP submission through the support mailbox's own server, with TLS required and identity checked. */
@Component
class SmtpReplySender {

    private static final String CONNECT_TIMEOUT_MS = "10000";
    private static final String IO_TIMEOUT_MS = "60000";
    private final EmailTransportSecurity transportSecurity;
    private final OutboundAddressPolicy addresses;

    SmtpReplySender(EmailTransportSecurity transportSecurity, OutboundAddressPolicy addresses) {
        this.addresses = addresses;
        this.transportSecurity = transportSecurity;
    }

    @FunctionalInterface
    interface Content {
        InputStream open() throws IOException;
    }

    record File(String filename, String contentType, Content content) {}

    record Outgoing(String recipient, String subject, String text, String messageKey, String inReplyTo,
            List<String> references, List<File> files) {}

    static final class SendException extends Exception {
        final String code;
        final boolean permanent;

        SendException(String code, boolean permanent) {
            super(code);
            this.code = code;
            this.permanent = permanent;
        }
    }

    void send(Mailbox mailbox, char[] password, Outgoing mail) throws SendException {
        Session session = session(mailbox);
        try {
            MimeMessage message = new FixedIdMessage(session, "<" + mail.messageKey() + ">");
            MimeMessageHelper helper = new MimeMessageHelper(message, !mail.files().isEmpty(), StandardCharsets.UTF_8.name());
            helper.setFrom(mailbox.displayName() == null
                    ? new InternetAddress(mailbox.address(), true)
                    : new InternetAddress(mailbox.address(), mailbox.displayName(), StandardCharsets.UTF_8.name()));
            helper.setTo(new InternetAddress(mail.recipient(), true));
            helper.setSubject(EmailParser.clean(mail.subject(), 500));
            helper.setText(mail.text(), false);
            for (File file : mail.files()) {
                helper.addAttachment(file.filename(), () -> file.content().open(),
                        file.contentType() == null ? "application/octet-stream" : file.contentType());
            }
            if (mail.inReplyTo() != null) message.setHeader("In-Reply-To", "<" + mail.inReplyTo() + ">");
            if (!mail.references().isEmpty()) {
                message.setHeader("References", String.join(" ", mail.references().stream().map(key -> "<" + key + ">").toList()));
            }
            message.saveChanges();
            try (Transport transport = session.getTransport()) {
                connect(transport, mailbox, password);
                transport.sendMessage(message, message.getAllRecipients());
            }
        } catch (jakarta.mail.AuthenticationFailedException failure) {
            throw new SendException("SMTP_AUTH_FAILED", true);
        } catch (UnsupportedEncodingException | IllegalArgumentException invalid) {
            throw new SendException("MESSAGE_INVALID", true);
        } catch (MessagingException failure) {
            throw classify(failure);
        }
    }

    void test(Mailbox mailbox, char[] password) throws SendException {
        try (Transport transport = session(mailbox).getTransport()) {
            connect(transport, mailbox, password);
        } catch (jakarta.mail.AuthenticationFailedException failure) {
            throw new SendException("SMTP_AUTH_FAILED", true);
        } catch (MessagingException failure) {
            throw classify(failure);
        }
    }

    private void connect(Transport transport, Mailbox mailbox, char[] password) throws MessagingException {
        try {
            addresses.requireAllowed(mailbox.smtpHost());
        } catch (UnknownHostException refused) {
            throw new MessagingException("The mail server address is not allowed.", refused);
        }
        transport.connect(mailbox.smtpHost(), mailbox.smtpPort(), mailbox.username(), new String(password));
    }

    private Session session(Mailbox mailbox) {
        boolean ssl = mailbox.smtpSecurity() == Security.SSL_TLS;
        String protocol = ssl ? "smtps" : "smtp";
        String prefix = "mail." + protocol + ".";
        Properties properties = new Properties();
        properties.put("mail.transport.protocol", protocol);
        properties.put(prefix + "auth", "true");
        properties.put(prefix + "connectiontimeout", CONNECT_TIMEOUT_MS);
        properties.put(prefix + "timeout", IO_TIMEOUT_MS);
        properties.put(prefix + "writetimeout", IO_TIMEOUT_MS);
        properties.put(prefix + "ssl.checkserveridentity", "true");
        properties.put(prefix + "ssl.protocols", "TLSv1.3 TLSv1.2");
        if (!ssl) {
            properties.put("mail.smtp.starttls.enable", "true");
            properties.put("mail.smtp.starttls.required", "true");
        }
        transportSecurity.customize(protocol, properties);
        return Session.getInstance(properties);
    }

    static SendException classify(MessagingException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnknownHostException) return new SendException("SMTP_HOST_UNKNOWN", true);
            if (cause instanceof SocketTimeoutException) return new SendException("SMTP_TIMEOUT", false);
            if (cause instanceof SSLException) return new SendException("SMTP_TLS_FAILED", true);
            Integer code = returnCode(cause);
            if (code != null) {
                if (code == 535 || code == 534 || code == 530) return new SendException("SMTP_AUTH_FAILED", true);
                if (code == 550 || code == 551 || code == 553) return new SendException("RECIPIENT_REJECTED", true);
                if (code == 552) return new SendException("SMTP_MESSAGE_TOO_LARGE", true);
                if (code >= 400 && code < 500) return new SendException("SMTP_TEMPORARY_FAILURE", false);
                if (code >= 500) return new SendException("SMTP_REJECTED", true);
            }
        }
        return new SendException("SMTP_UNAVAILABLE", false);
    }

    private static Integer returnCode(Throwable cause) {
        try {
            Method method = cause.getClass().getMethod("getReturnCode");
            Object value = method.invoke(cause);
            return value instanceof Integer code && code > 0 ? code : null;
        } catch (ReflectiveOperationException | RuntimeException absent) {
            return null;
        }
    }

    /** Keeps the deterministic Message-ID instead of the one Jakarta Mail generates on save. */
    private static final class FixedIdMessage extends MimeMessage {
        private final String messageId;

        FixedIdMessage(Session session, String messageId) {
            super(session);
            this.messageId = messageId;
        }

        @Override
        protected void updateMessageID() throws MessagingException {
            setHeader("Message-ID", messageId);
        }
    }
}
