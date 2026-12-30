package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.OutboundAddressPolicy;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Security;
import com.unifiedsupportinbox.provider.email.internal.EmailParser.ParsedEmail;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.FetchProfile;
import jakarta.mail.Folder;
import jakarta.mail.FolderNotFoundException;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Properties;
import javax.net.ssl.SSLException;
import org.springframework.stereotype.Component;

/**
 * Read-only IMAP access. The folder is always opened READ_ONLY and bodies are fetched with PEEK semantics,
 * so the integration never marks, moves or deletes the customer's mail. Every call opens and closes its own
 * connection and runs without any open database transaction.
 */
@Component
class ImapGateway {

    static final int BATCH = 25;
    private final EmailTransportSecurity transportSecurity;
    private final OutboundAddressPolicy addresses;

    ImapGateway(EmailTransportSecurity transportSecurity, OutboundAddressPolicy addresses) {
        this.addresses = addresses;
        this.transportSecurity = transportSecurity;
    }

    private static final String CONNECT_TIMEOUT_MS = "10000";
    private static final String IO_TIMEOUT_MS = "30000";

    record Fetched(long uid, ParsedEmail email, Instant receivedAt) {}

    record Batch(long uidValidity, long cursor, List<Fetched> messages, int malformed, boolean validityChanged) {}

    static final class ImapException extends Exception {
        final String code;
        final boolean permanent;

        ImapException(String code, boolean permanent) {
            super(code);
            this.code = code;
            this.permanent = permanent;
        }
    }

    /** Verifies the login and the folder without reading any message. */
    void test(Mailbox mailbox, char[] password) throws ImapException {
        try (Connection connection = open(mailbox, password)) {
            ((UIDFolder) connection.folder).getUIDValidity();
        } catch (MessagingException failure) {
            throw classify(failure);
        }
    }

    /**
     * Reads up to {@link #BATCH} messages newer than the cursor. On the first poll (no UIDVALIDITY yet) only
     * mail received at or after {@code monitoringSince} is returned, so connecting a mailbox never imports
     * its history.
     */
    Batch poll(Mailbox mailbox, char[] password) throws ImapException {
        try (Connection connection = open(mailbox, password)) {
            UIDFolder uids = (UIDFolder) connection.folder;
            long validity = uids.getUIDValidity();
            long next = uids.getUIDNext();
            long newest = next > 0 ? next - 1 : 0;
            List<Message> candidates;
            boolean changed = mailbox.uidValidity() != null && mailbox.uidValidity() != validity;
            long cursor;
            if (mailbox.uidValidity() == null || changed) {
                Instant since = changed ? Instant.now().minus(1, ChronoUnit.HOURS) : mailbox.monitoringSince();
                Message[] found = connection.folder.search(new ReceivedDateTerm(ComparisonTerm.GE,
                        Date.from(since.truncatedTo(ChronoUnit.DAYS))));
                List<Message> recent = new ArrayList<>();
                for (Message message : found) {
                    Date received = message.getReceivedDate();
                    if (received != null && !received.toInstant().isBefore(since)) recent.add(message);
                }
                candidates = recent;
                cursor = 0;
            } else {
                cursor = mailbox.lastUid();
                if (cursor >= newest && next > 0) return new Batch(validity, cursor, List.of(), 0, false);
                candidates = Arrays.asList(uids.getMessagesByUID(cursor + 1, UIDFolder.MAXUID));
            }
            FetchProfile profile = new FetchProfile();
            profile.add(UIDFolder.FetchProfileItem.UID);
            profile.add(FetchProfile.Item.ENVELOPE);
            profile.add(FetchProfile.Item.CONTENT_INFO);
            profile.add("Auto-Submitted");
            profile.add("Precedence");
            profile.add("References");
            profile.add("In-Reply-To");
            profile.add("Return-Path");
            connection.folder.fetch(candidates.toArray(Message[]::new), profile);

            List<Message> ordered = new ArrayList<>();
            for (Message message : candidates) {
                if (message != null && uids.getUID(message) > cursor) ordered.add(message);
            }
            ordered.sort(Comparator.comparingLong(message -> uid(uids, message)));
            if (ordered.size() > BATCH) ordered = ordered.subList(0, BATCH);

            List<Fetched> messages = new ArrayList<>();
            int malformed = 0;
            long highest = (mailbox.uidValidity() == null || changed) ? Math.max(0, newest) : cursor;
            for (Message message : ordered) {
                long uid = uids.getUID(message);
                try {
                    String fallback = "uid-" + validity + "-" + uid + "@" + mailbox.address();
                    ParsedEmail email = EmailParser.parse(message, fallback, mailbox.address());
                    Date received = message.getReceivedDate();
                    messages.add(new Fetched(uid, email, received == null ? Instant.now() : received.toInstant()));
                } catch (MessagingException | IOException | RuntimeException malformedMessage) {
                    malformed++;
                }
                highest = Math.max(highest, uid);
            }
            if ((mailbox.uidValidity() == null || changed) && ordered.size() == BATCH) {
                // More history than one batch at first contact: continue from the last message handled.
                highest = uid(uids, ordered.getLast());
            }
            return new Batch(validity, highest, List.copyOf(messages), malformed, changed);
        } catch (MessagingException failure) {
            throw classify(failure);
        }
    }

    /**
     * Copies one attachment section into a private temporary file, bounded by {@code maxBytes}. Returns null
     * when the message or section no longer exists (for example the customer deleted the e-mail).
     */
    Path fetchPart(Mailbox mailbox, char[] password, long uidValidity, long uid, String path, long maxBytes)
            throws ImapException, IOException, TooLarge {
        try (Connection connection = open(mailbox, password)) {
            UIDFolder uids = (UIDFolder) connection.folder;
            if (uids.getUIDValidity() != uidValidity) return null;
            Message message = uids.getMessageByUID(uid);
            if (message == null) return null;
            Part part = EmailParser.partAt(message, path).orElse(null);
            if (part == null) return null;
            Path file = Files.createTempFile("usi-email-in-", ".bin");
            boolean kept = false;
            try (InputStream input = part.getInputStream(); var output = Files.newOutputStream(file)) {
                byte[] buffer = new byte[64 * 1024];
                long total = 0;
                for (int read; (read = input.read(buffer)) != -1; ) {
                    total += read;
                    if (total > maxBytes) throw new TooLarge();
                    output.write(buffer, 0, read);
                }
                kept = true;
                return file;
            } finally {
                if (!kept) Files.deleteIfExists(file);
            }
        } catch (MessagingException failure) {
            throw classify(failure);
        }
    }

    static final class TooLarge extends Exception {
        TooLarge() {
            super("POLICY_ATTACHMENT_SIZE");
        }
    }

    private static long uid(UIDFolder uids, Message message) {
        try {
            return uids.getUID(message);
        } catch (MessagingException failure) {
            return Long.MAX_VALUE;
        }
    }

    private Connection open(Mailbox mailbox, char[] password) throws MessagingException {
        boolean ssl = mailbox.imapSecurity() == Security.SSL_TLS;
        String protocol = ssl ? "imaps" : "imap";
        Properties properties = new Properties();
        String prefix = "mail." + protocol + ".";
        properties.put(prefix + "connectiontimeout", CONNECT_TIMEOUT_MS);
        properties.put(prefix + "timeout", IO_TIMEOUT_MS);
        properties.put(prefix + "writetimeout", IO_TIMEOUT_MS);
        properties.put(prefix + "ssl.checkserveridentity", "true");
        properties.put(prefix + "ssl.protocols", "TLSv1.3 TLSv1.2");
        properties.put(prefix + "partialfetch", "true");
        properties.put(prefix + "peek", "true");
        if (!ssl) {
            properties.put("mail.imap.starttls.enable", "true");
            properties.put("mail.imap.starttls.required", "true");
        }
        transportSecurity.customize(protocol, properties);
        Session session = Session.getInstance(properties);
        Store store = session.getStore(protocol);
        try {
            addresses.requireAllowed(mailbox.imapHost());
        } catch (UnknownHostException refused) {
            throw new MessagingException("The mail server address is not allowed.", refused);
        }
        store.connect(mailbox.imapHost(), mailbox.imapPort(), mailbox.username(), new String(password));
        try {
            Folder folder = store.getFolder(mailbox.folder());
            folder.open(Folder.READ_ONLY);
            return new Connection(store, folder);
        } catch (MessagingException | RuntimeException failure) {
            store.close();
            throw failure;
        }
    }

    static ImapException classify(MessagingException failure) {
        if (failure instanceof AuthenticationFailedException) return new ImapException("IMAP_AUTH_FAILED", true);
        if (failure instanceof FolderNotFoundException) return new ImapException("IMAP_FOLDER_NOT_FOUND", true);
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof UnknownHostException) return new ImapException("IMAP_HOST_UNKNOWN", true);
            if (cause instanceof SocketTimeoutException) return new ImapException("IMAP_TIMEOUT", false);
            if (cause instanceof SSLException) return new ImapException("IMAP_TLS_FAILED", true);
        }
        return new ImapException("IMAP_UNAVAILABLE", false);
    }

    private record Connection(Store store, Folder folder) implements AutoCloseable {
        @Override
        public void close() {
            try {
                if (folder.isOpen()) folder.close(false);
            } catch (MessagingException ignored) {
                // Best effort: the connection is closed below.
            }
            try {
                store.close();
            } catch (MessagingException ignored) {
                // Best effort.
            }
        }
    }
}
