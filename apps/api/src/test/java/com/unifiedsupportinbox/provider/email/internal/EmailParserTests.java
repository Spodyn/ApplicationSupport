package com.unifiedsupportinbox.provider.email.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.util.Properties;
import org.junit.jupiter.api.Test;

class EmailParserTests {

    private static final String MAILBOX = "support@example.test";

    @Test
    void htmlOnlyMailBecomesPlainTextWithoutScriptsOrMarkup() throws Exception {
        MimeMessage message = base("ola@client.test");
        message.setContent("<html><head><style>p{}</style><script>alert(1)</script></head><body><p>Dzie&#324; dobry</p>"
                + "<p>Linia&nbsp;2<br>Linia 3 &lt;b&gt;</p></body></html>", "text/html; charset=UTF-8");
        message.saveChanges();
        var parsed = EmailParser.parse(message, "fallback", MAILBOX);
        assertThat(parsed.text()).isEqualTo("Dzień dobry\nLinia 2\nLinia 3 <b>");
        assertThat(parsed.text()).doesNotContain("alert").doesNotContain("<p>");
    }

    @Test
    void aReplyKeepsOnlyTheNewTextAboveTheQuotedHistory() throws Exception {
        MimeMessage message = base("ola@client.test");
        message.setText("Dziękuję, działa.\n\nW dniu 2 grudnia 2026 Support pisze:\n> Prosimy o restart.\n> Pozdrawiamy", "UTF-8");
        message.saveChanges();
        message.setHeader("In-Reply-To", "<usi.abc@example.test>");
        var parsed = EmailParser.parse(message, "fallback", MAILBOX);
        assertThat(parsed.text()).isEqualTo("Dziękuję, działa.");
        assertThat(parsed.referenceKeys()).containsExactly("usi.abc@example.test");
    }

    @Test
    void referencesAreOrderedFromTheDirectParentToTheThreadRoot() {
        assertThat(EmailParser.messageKeys("<a@x> <b@x>\r\n <c@x>")).containsExactly("a@x", "b@x", "c@x");
        assertThat(EmailParser.messageKeys("not an id")).isEmpty();
        assertThat(EmailParser.key("x".repeat(300) + "@x")).startsWith("sha256:").hasSize(71);
    }

    @Test
    void automaticMailBouncesAndTheMailboxOwnCopiesAreFlagged() throws Exception {
        MimeMessage autoReply = base("ola@client.test");
        autoReply.setText("Out of office", "UTF-8");
        autoReply.setHeader("Auto-Submitted", "auto-replied");
        assertThat(EmailParser.parse(autoReply, "f", MAILBOX).automated()).isTrue();

        MimeMessage bulk = base("news@client.test");
        bulk.setText("Newsletter", "UTF-8");
        bulk.setHeader("Precedence", "bulk");
        assertThat(EmailParser.parse(bulk, "f", MAILBOX).automated()).isTrue();

        MimeMessage bounce = base("MAILER-DAEMON@relay.test");
        bounce.setText("Undelivered", "UTF-8");
        assertThat(EmailParser.parse(bounce, "f", MAILBOX).automated()).isTrue();

        MimeMessage own = base(MAILBOX);
        own.setText("Copy of our reply", "UTF-8");
        assertThat(EmailParser.parse(own, "f", MAILBOX).automated()).isTrue();

        MimeMessage human = base("ola@client.test");
        human.setText("Pomocy", "UTF-8");
        human.setHeader("Auto-Submitted", "no");
        assertThat(EmailParser.parse(human, "f", MAILBOX).automated()).isFalse();
    }

    @Test
    void attachmentsAreListedBySectionWithSanitizedNamesAndBodiesAreBounded() throws Exception {
        MimeMessage message = base("ola@client.test");
        MimeBodyPart text = new MimeBodyPart();
        text.setText("x".repeat(EmailParser.MAX_BODY_CHARS + 50), "UTF-8");
        MimeBodyPart file = new MimeBodyPart();
        file.setContent(new byte[] {1, 2, 3}, "application/pdf");
        file.setFileName("..\\..\\faktura\u0007.pdf");
        file.setDisposition(MimeBodyPart.ATTACHMENT);
        message.setContent(new MimeMultipart(text, file));
        message.saveChanges();
        var parsed = EmailParser.parse(message, "fallback", MAILBOX);
        assertThat(parsed.text()).hasSize(EmailParser.MAX_BODY_CHARS + 2).endsWith("\n…");
        assertThat(parsed.attachments()).singleElement().satisfies(part -> {
            assertThat(part.partPath()).isEqualTo("2");
            assertThat(part.contentType()).isEqualTo("application/pdf");
            assertThat(part.filename()).doesNotContain("\u0007");
        });
        assertThat(EmailParser.partAt(message, "2")).isPresent();
        assertThat(EmailParser.partAt(message, "9")).isEmpty();
    }

    @Test
    void replySubjectsAreNotPrefixedTwiceAndMessageIdsAreStablePerDelivery() {
        assertThat(EmailMessageDeliveryProvider.replySubject("Awaria drukarki")).isEqualTo("Re: Awaria drukarki");
        assertThat(EmailMessageDeliveryProvider.replySubject("RE: Awaria")).isEqualTo("RE: Awaria");
        assertThat(EmailMessageDeliveryProvider.messageKey("k1", MAILBOX))
                .isEqualTo(EmailMessageDeliveryProvider.messageKey("k1", MAILBOX)).endsWith("@example.test")
                .isNotEqualTo(EmailMessageDeliveryProvider.messageKey("k2", MAILBOX));
    }

    private static MimeMessage base(String from) throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
        message.setFrom(new InternetAddress(from));
        message.setSubject("Temat", "UTF-8");
        return message;
    }
}
