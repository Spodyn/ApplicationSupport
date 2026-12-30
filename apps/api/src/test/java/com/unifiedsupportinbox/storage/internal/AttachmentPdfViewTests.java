package com.unifiedsupportinbox.storage.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.storage.AttachmentMetadata;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import com.unifiedsupportinbox.storage.AttachmentScanStatus;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

class AttachmentPdfViewTests {

    private final UUID caseId = UUID.randomUUID();
    private final UUID id = UUID.randomUUID();
    private final AttachmentMetadataCatalog metadata = mock(AttachmentMetadataCatalog.class);
    private final AttachmentObjectStorage objects = mock(AttachmentObjectStorage.class);
    private final AttachmentSecurityService security = mock(AttachmentSecurityService.class);
    private final AttachmentController controller = new AttachmentController(new SecureAttachmentService(
            mock(JdbcTemplate.class), metadata, objects, new AttachmentFilePolicy(), security));
    private final Authentication viewer =
            UsernamePasswordAuthenticationToken.authenticated(UUID.randomUUID().toString(), null, java.util.List.of());

    @Test
    void cleanPdfOpensInlineUnderItsStoredNameAndOnlyInThisApplication() throws Exception {
        stored("application/pdf");

        var response = controller.pdf(caseId, id, "another-name.pdf", viewer);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PDF);
        assertThat(response.getHeaders().getContentDisposition().isInline()).isTrue();
        assertThat(response.getHeaders().getContentDisposition().getFilename()).isEqualTo("umowa żółta.pdf");
        assertThat(response.getHeaders().getFirst("Content-Security-Policy"))
                .contains("default-src 'none'").contains("frame-ancestors 'self'");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody().getInputStream().readAllBytes()).hasSize(3);
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/plain", "image/png", "application/octet-stream"})
    void otherContentIsNeverShownAsPdf(String detected) {
        stored(detected);

        assertThatThrownBy(() -> controller.pdf(caseId, id, "umowa.pdf", viewer)).isInstanceOf(ApiProblemException.class);
        verifyNoInteractions(objects);
    }

    @Test
    void downloadStaysAnAttachmentWithoutTheFramingException() {
        stored("application/pdf");

        var response = controller.download(caseId, id, viewer);

        assertThat(response.getHeaders().getContentDisposition().isAttachment()).isTrue();
        assertThat(response.getHeaders().getFirst("Content-Security-Policy")).isNull();
    }

    @Test
    void quarantinedOrForeignPdfIsRefused() {
        stored("application/pdf");
        when(security.requireClean(id)).thenThrow(mock(AttachmentQuarantinedException.class));
        assertThatThrownBy(() -> controller.pdf(caseId, id, "umowa.pdf", viewer)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> controller.pdf(UUID.randomUUID(), id, "umowa.pdf", viewer))
                .isInstanceOf(ApiProblemException.class);
        verifyNoInteractions(objects);
    }

    private void stored(String detected) {
        AttachmentMetadata item = new AttachmentMetadata(id, UUID.randomUUID(), "attachments/aa/key", "umowa żółta.pdf",
                "application/pdf", detected, 3, "sha", AttachmentScanStatus.CLEAN, null, null, Instant.now());
        when(metadata.belongsToCase(id, caseId)).thenReturn(true);
        when(metadata.findById(id)).thenReturn(Optional.of(item));
        when(security.requireClean(id)).thenReturn(item);
        when(objects.open(any())).thenReturn(new ByteArrayInputStream(new byte[] {1, 2, 3}));
    }
}
