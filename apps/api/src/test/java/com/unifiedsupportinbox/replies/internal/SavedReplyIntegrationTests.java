package com.unifiedsupportinbox.replies.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.replies.internal.SavedReplyService.Scope;
import com.unifiedsupportinbox.replies.internal.SavedReplyService.SavedReplyInput;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** DEC-SAVED-REPLIES-001: visibility, write rights, shortcut uniqueness, archive and usage statistics. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class SavedReplyIntegrationTests {

    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    @Autowired SavedReplyService replies;
    @Autowired JdbcTemplate jdbc;
    UsernamePasswordAuthenticationToken admin;
    UsernamePasswordAuthenticationToken agent;
    UsernamePasswordAuthenticationToken colleague;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void fixture() {
        TestInfrastructure.resetPostgres(POSTGRES);
        admin = user("admin@example.test", "ADMIN");
        agent = user("agent@example.test", "USER");
        colleague = user("colleague@example.test", "USER");
    }

    private UsernamePasswordAuthenticationToken user(String email, String role) {
        UUID id = jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES (?,?,?,TRUE) RETURNING id",
                UUID.class, email, email, role);
        return new UsernamePasswordAuthenticationToken(id.toString(), "", List.of(new SimpleGrantedAuthority("ROLE_" + role)));
    }

    private static SavedReplyInput input(Scope scope, String name, String shortcut) {
        return new SavedReplyInput(scope, name, shortcut, "Faktury", "pl", "Dzień dobry {{osoba}}, w załączeniu **faktura**.", null);
    }

    @Test
    void personalRepliesAreVisibleOnlyToTheirAuthorAndTeamRepliesToEveryone() {
        var team = replies.create(admin, input(Scope.TEAM, "Faktura", "/Faktura"));
        var personal = replies.create(agent, input(Scope.PERSONAL, "Moja faktura", "moja"));

        assertThat(team.shortcut()).isEqualTo("faktura");
        assertThat(replies.list(agent, false).replies()).extracting(SavedReplyService.SavedReplyView::id).contains(team.id(), personal.id());
        assertThat(replies.list(colleague, false).replies()).extracting(SavedReplyService.SavedReplyView::id)
                .contains(team.id()).doesNotContain(personal.id());
        var seenByAgent = replies.list(agent, false).replies().stream().filter(r -> r.id().equals(team.id())).findFirst().orElseThrow();
        assertThat(seenByAgent.editable()).isFalse();
        assertThat(replies.list(admin, false).replies().stream().filter(r -> r.id().equals(team.id())).findFirst().orElseThrow().editable()).isTrue();
    }

    @Test
    void onlyAdministratorsWriteTeamRepliesAndNobodyEditsSomeoneElsesPersonalReply() {
        assertThatThrownBy(() -> replies.create(agent, input(Scope.TEAM, "Zespołowa", null))).isInstanceOf(ApiProblemException.class);
        var team = replies.create(admin, input(Scope.TEAM, "Zespołowa", null));
        assertThatThrownBy(() -> replies.update(agent, team.id(), input(null, "Zmiana", null))).isInstanceOf(ApiProblemException.class);
        var personal = replies.create(agent, input(Scope.PERSONAL, "Prywatna", null));
        assertThatThrownBy(() -> replies.update(colleague, personal.id(), input(null, "Przejęta", null)))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("not found");
        assertThatThrownBy(() -> replies.update(admin, personal.id(), input(null, "Admin też nie", null))).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> replies.update(agent, personal.id(), input(Scope.TEAM, "Awans", null))).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void activeShortcutsAreUniquePerScopeAndOwnerAndArchivingFreesThem() {
        var first = replies.create(admin, input(Scope.TEAM, "Pierwsza", "przerwa"));
        assertThatThrownBy(() -> replies.create(admin, input(Scope.TEAM, "Druga", "przerwa"))).isInstanceOf(ApiProblemException.class)
                .hasMessageContaining("shortcut");
        // A personal reply may use the same shortcut as a team reply, and colleagues may reuse each other's.
        replies.create(agent, input(Scope.PERSONAL, "Moja awaria", "przerwa"));
        replies.create(colleague, input(Scope.PERSONAL, "Też awaria", "przerwa"));

        replies.archive(admin, first.id(), true);
        var replacement = replies.create(admin, input(Scope.TEAM, "Nowa", "przerwa"));
        assertThat(replies.list(agent, false).replies()).extracting(SavedReplyService.SavedReplyView::id).doesNotContain(first.id());
        assertThat(replies.list(admin, true).replies()).extracting(SavedReplyService.SavedReplyView::id).contains(first.id(), replacement.id());
        assertThatThrownBy(() -> replies.archive(admin, first.id(), false)).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> replies.create(agent, input(Scope.PERSONAL, "Zły skrót", "Ż!"))).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void staleVersionsConflictAndUsageIsCountedForVisibleActiveReplies() {
        var reply = replies.create(agent, input(Scope.PERSONAL, "Licznik", null));
        var updated = replies.update(agent, reply.id(), new SavedReplyInput(null, "Licznik 2", null, null, "en", "Hello", reply.version()));
        assertThat(updated.language()).isEqualTo("en");
        assertThatThrownBy(() -> replies.update(agent, reply.id(), new SavedReplyInput(null, "Stara", null, null, "pl", "x", reply.version())))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("changed by someone else");

        replies.recordUse(agent, reply.id());
        replies.recordUse(agent, reply.id());
        var counted = replies.list(agent, false).replies().stream().filter(r -> r.id().equals(reply.id())).findFirst().orElseThrow();
        assertThat(counted.usageCount()).isEqualTo(2);
        assertThat(counted.lastUsedAt()).isNotNull();
        assertThatThrownBy(() -> replies.recordUse(colleague, reply.id())).isInstanceOf(ApiProblemException.class);
        replies.archive(agent, reply.id(), true);
        assertThatThrownBy(() -> replies.recordUse(agent, reply.id())).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void theEditableStarterSetIsAvailableToEveryUser() {
        assertThat(replies.list(agent, false).replies()).extracting(SavedReplyService.SavedReplyView::shortcut)
                .contains("powitanie", "przyjete", "szczegoly", "technika", "awaria", "pozagodzinami", "potwierdz", "zamkniecie");
    }

    @Test
    void teamChangesAreAuditedWithoutTheBody() {
        var team = replies.create(admin, input(Scope.TEAM, "Audyt", "audyt"));
        replies.archive(admin, team.id(), true);
        assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE entity_id = ? ORDER BY occurred_at", String.class, team.id()))
                .containsExactly("SAVED_REPLY_CREATED", "SAVED_REPLY_ARCHIVED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE '%faktura%'", Integer.class)).isZero();
    }
}
