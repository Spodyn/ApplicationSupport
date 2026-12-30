package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.ObjectMapper;

/** Stores write-only application credentials in the protected session volume. */
final class TdlibCredentialVault {
    private static final byte[] CONTEXT = "USI Telegram credential vault v1".getBytes(StandardCharsets.US_ASCII);
    private static final int NONCE_SIZE = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path directory;
    private final Path file;
    private final SecretKeySpec key;
    private final ObjectMapper json;

    TdlibCredentialVault(Path directory, String serverKey, ObjectMapper json) {
        this.directory = directory.toAbsolutePath().normalize();
        this.file = this.directory.resolve("telegram-application.enc");
        this.json = json;
        try {
            var hmac = Mac.getInstance("HmacSHA256");
            hmac.init(new SecretKeySpec(serverKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] keyBytes = hmac.doFinal(CONTEXT);
            this.key = new SecretKeySpec(keyBytes, "AES");
            Arrays.fill(keyBytes, (byte) 0);
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("Telegram credential vault is unavailable.");
        }
    }

    boolean exists() {
        return Files.exists(file, java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    void create(int apiId, String apiHash) {
        byte[] session = new byte[32];
        RANDOM.nextBytes(session);
        try {
            write(apiId, apiHash, Base64.getEncoder().encodeToString(session), false);
        } finally {
            Arrays.fill(session, (byte) 0);
        }
    }

    void replace(int apiId, String apiHash) {
        var previous = read();
        if (previous == null) throw ApiProblemException.conflict("Telegram credential storage is unavailable.");
        // The authorization database remains encrypted with the same key.
        write(apiId, apiHash, previous.sessionKey(), true);
    }

    private void write(int apiId, String apiHash, String sessionKey, boolean replace) {
        if (apiId <= 0 || !validHash(apiHash)) throw ApiProblemException.validationFailed("Invalid Telegram application credentials.");
        byte[] nonce = new byte[NONCE_SIZE];
        RANDOM.nextBytes(nonce);
        byte[] payload = json.writeValueAsBytes(new Credentials(apiId, apiHash, sessionKey));
        Path staging = null;
        try {
            var encrypted = cipher(Cipher.ENCRYPT_MODE, nonce).doFinal(payload);
            // Windows has no POSIX modes; there the profile folder's own access list protects the encrypted file.
            staging = directory.getFileSystem().supportedFileAttributeViews().contains("posix")
                    ? Files.createTempFile(directory, ".telegram-application-", ".tmp",
                            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
                    : Files.createTempFile(directory, ".telegram-application-", ".tmp");
            Files.write(staging, ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
            if (replace) {
                Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } else {
                // Atomic create-if-absent on the protected volume.
                Files.createLink(file, staging);
            }
        } catch (java.nio.file.FileAlreadyExistsException conflict) {
            throw ApiProblemException.conflict("Telegram application credentials are already configured.");
        } catch (IOException | GeneralSecurityException | UnsupportedOperationException unavailable) {
            throw ApiProblemException.conflict("Telegram credential storage is unavailable.");
        } finally {
            Arrays.fill(payload, (byte) 0);
            if (staging != null) {
                try { Files.deleteIfExists(staging); } catch (IOException ignored) { }
            }
        }
    }

    Credentials read() {
        try {
            if (Files.isSymbolicLink(file) || !Files.isRegularFile(file) || Files.size(file) > 1024) return null;
            byte[] stored = Files.readAllBytes(file);
            if (stored.length <= NONCE_SIZE + 16) return null;
            byte[] nonce = Arrays.copyOfRange(stored, 0, NONCE_SIZE);
            byte[] plain = cipher(Cipher.DECRYPT_MODE, nonce).doFinal(stored, NONCE_SIZE, stored.length - NONCE_SIZE);
            try {
                return json.readValue(plain, Credentials.class);
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        } catch (IOException | GeneralSecurityException | RuntimeException unavailable) {
            return null;
        }
    }

    private Cipher cipher(int operation, byte[] nonce) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(operation, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(CONTEXT);
        return cipher;
    }

    static boolean validHash(String hash) {
        return hash != null && hash.matches("[A-Fa-f0-9]{32}");
    }

    record Credentials(int apiId, String apiHash, String sessionKey) {
        @Override public String toString() { return "TelegramApplicationCredentials[redacted]"; }
    }
}
