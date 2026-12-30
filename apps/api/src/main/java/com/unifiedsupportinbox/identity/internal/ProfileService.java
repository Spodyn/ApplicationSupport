package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.identity.UserRole;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** DEC-USER-PROFILE-001: every person edits their own name, job title and picture; role and e-mail stay with administrators. */
@Service
class ProfileService {
    private final UserAccountRepository users;
    private final JdbcTemplate jdbc;
    private final AuditEventStore audit;

    ProfileService(UserAccountRepository users, JdbcTemplate jdbc, AuditEventStore audit) {
        this.users = users;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    Profile get(UUID userId) {
        return profile(user(userId));
    }

    @Transactional
    Profile save(UUID userId, String firstName, String lastName, String jobTitle) {
        String first = clean(firstName, 100, "First name");
        String last = clean(lastName, 99, "Last name");
        String title = clean(jobTitle, 80, "Job title");
        if (first.isEmpty()) throw ApiProblemException.validationFailed("First name is required.");
        UserAccount user = user(userId);
        Profile before = profile(user);
        user.updateProfile(user.email(), last.isEmpty() ? first : first + " " + last, user.role());
        users.saveAndFlush(user);
        jdbc.update("""
                INSERT INTO user_profiles (user_id, job_title) VALUES (?, ?)
                ON CONFLICT (user_id) DO UPDATE SET job_title = EXCLUDED.job_title, updated_at = now()
                """, userId, title.isEmpty() ? null : title);
        Profile after = profile(user);
        if (!after.equals(before)) {
            audit.appendChange(actorType(user), userId, "USER_PROFILE_UPDATED", "USER", userId, visible(before), visible(after), Map.of());
        }
        return after;
    }

    @Transactional
    Profile savePicture(UUID userId, byte[] upload) {
        byte[] picture = ProfilePicture.normalize(upload);
        UserAccount user = user(userId);
        jdbc.update("""
                INSERT INTO user_profiles (user_id, picture, picture_version) VALUES (?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE
                    SET (picture, picture_version, updated_at) = (EXCLUDED.picture, EXCLUDED.picture_version, now())
                """, userId, picture, ProfilePicture.version(picture));
        audit.append(actorType(user), userId, "USER_PICTURE_UPDATED", "USER", userId, null, Map.of());
        return profile(user);
    }

    @Transactional
    Profile removePicture(UUID userId) {
        UserAccount user = user(userId);
        if (jdbc.update("UPDATE user_profiles SET picture = NULL, picture_version = NULL, updated_at = now() WHERE user_id = ? AND picture IS NOT NULL",
                userId) > 0) {
            audit.append(actorType(user), userId, "USER_PICTURE_REMOVED", "USER", userId, null, Map.of());
        }
        return profile(user);
    }

    @Transactional(readOnly = true)
    byte[] picture(UUID userId) {
        List<byte[]> found = jdbc.query("SELECT picture FROM user_profiles WHERE user_id = ? AND picture IS NOT NULL",
                (rs, row) -> rs.getBytes(1), userId);
        if (found.isEmpty()) throw ApiProblemException.notFound("This person has no picture.");
        return found.getFirst();
    }

    /** Address of the current picture or {@code null}; the version changes with the picture, so browsers may keep it. */
    String pictureUrl(UUID userId) {
        return row(userId).pictureUrl();
    }

    private Profile profile(UserAccount user) {
        Row row = row(user.id());
        String name = user.displayName();
        int split = name.lastIndexOf(' ');
        return new Profile(split < 0 ? name : name.substring(0, split), split < 0 ? "" : name.substring(split + 1),
                name, user.email(), user.role(), row.jobTitle(), row.pictureUrl());
    }

    private Row row(UUID userId) {
        return jdbc.query("SELECT job_title, picture_version FROM user_profiles WHERE user_id = ?",
                (rs, n) -> new Row(rs.getString(1), rs.getString(2) == null ? null
                        : "/api/v1/users/" + userId + "/picture?v=" + rs.getString(2)), userId)
                .stream().findFirst().orElse(new Row(null, null));
    }

    private UserAccount user(UUID userId) {
        return users.findById(userId).orElseThrow(ApiProblemException::authenticationRequired);
    }

    private static Map<String, Object> visible(Profile profile) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("fullName", profile.fullName());
        fields.put("jobTitle", profile.jobTitle());
        return fields;
    }

    private static AuditActorType actorType(UserAccount user) {
        return user.role().administrator() ? AuditActorType.ADMIN : AuditActorType.USER;
    }

    private static String clean(String value, int maximum, String field) {
        String text = value == null ? "" : value.replaceAll("[\\s\\p{Cntrl}]+", " ").strip();
        if (text.length() > maximum) throw ApiProblemException.validationFailed(field + " must not exceed " + maximum + " characters.");
        return text;
    }

    record Profile(String firstName, String lastName, String fullName, String email, UserRole role, String jobTitle, String pictureUrl) { }
    private record Row(String jobTitle, String pictureUrl) { }
}
