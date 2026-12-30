package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/** The own profile; the account always comes from the session. Pictures are readable by signed-in colleagues only. */
@RestController
@RequestMapping("/api/v1/users")
class ProfileController {
    private final ProfileService profiles;

    ProfileController(ProfileService profiles) {
        this.profiles = profiles;
    }

    @GetMapping("/me/profile")
    ProfileService.Profile get(Authentication authentication) {
        return profiles.get(userId(authentication));
    }

    @PutMapping("/me/profile")
    ProfileService.Profile save(@RequestBody ProfileRequest input, Authentication authentication) {
        return profiles.save(userId(authentication), input.firstName(), input.lastName(), input.jobTitle());
    }

    @PutMapping(value = "/me/profile/picture", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ProfileService.Profile savePicture(@RequestPart("file") MultipartFile file, Authentication authentication) throws IOException {
        UUID user = userId(authentication);
        if (file.getSize() > ProfilePicture.MAX_UPLOAD_BYTES) {
            throw ApiProblemException.validationFailed("The picture must be a PNG or JPEG file up to 2 MB.");
        }
        return profiles.savePicture(user, file.getBytes());
    }

    @DeleteMapping("/me/profile/picture")
    ProfileService.Profile removePicture(Authentication authentication) {
        return profiles.removePicture(userId(authentication));
    }

    @GetMapping("/{userId}/picture")
    ResponseEntity<byte[]> picture(@PathVariable UUID userId) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
                .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePrivate())
                .body(profiles.picture(userId));
    }

    private static UUID userId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            throw ApiProblemException.authenticationRequired();
        }
        return principal.userId();
    }

    record ProfileRequest(String firstName, String lastName, String jobTitle) { }
}
