package org.cardanofoundation.lob.app.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.cardanofoundation.lob.app.support.security.access.PermissionCatalogue;
import org.cardanofoundation.lob.app.support.security.access.PermissionCatalogueEnvironmentPostProcessor;

/**
 * The permission catalogue comes with the platform, the roles and permissions in Keycloak come from this repository.
 * When a new platform version adds a permission or a group, this fails until the Keycloak files have it too.
 */
class KeycloakPermissionsTest {

    private static final String REALM = "reeve-master";
    private static final String PERMISSIONS_CLIENT = "reeve-api";
    private static final String MIGRATIONS = "keycloak-migrations/keycloak-config-cli";

    private final PermissionCatalogue catalogue = new PermissionCatalogue(PermissionCatalogueEnvironmentPostProcessor.shippedCatalogue());

    @ParameterizedTest
    @ValueSource(strings = {"keycloak-migrations/keycloak-config-cli/003-group-access-model.json", "keycloak-config/realm-export.json"})
    void keycloakHasExactlyThePermissionsOfTheCatalogue(String file) throws IOException {
        JsonNode realm = realm(file);

        assertThat(names(realm.path("roles").path("client").path(PERMISSIONS_CLIENT)))
                .containsExactlyInAnyOrderElementsOf(catalogue.getPermissions());
    }

    @ParameterizedTest
    @ValueSource(strings = {"keycloak-migrations/keycloak-config-cli/003-group-access-model.json", "keycloak-config/realm-export.json"})
    void keycloakHasTheRolesOfTheOrganisationGroups(String file) throws IOException {
        Set<String> rolesUsed = new LinkedHashSet<>(catalogue.getGroupLayout().values());
        rolesUsed.add(catalogue.getOrganisationRole());

        assertThat(names(realm(file).path("roles").path("realm"))).containsAll(rolesUsed);
    }

    /**
     * Every run applies all migrations in order, and a role's {@code composites} list is desired state: a role that a
     * later migration declares differently from 003 loses and regains permissions on every run. So every role and
     * permission a later migration (004 and up) declares must be declared identically in 003.
     */
    @ParameterizedTest
    @MethodSource("laterMigrations")
    void laterMigrationsDeclareRolesExactlyAs003(String file) throws IOException {
        JsonNode base = realm(MIGRATIONS + "/003-group-access-model.json");
        JsonNode later = realm(file);

        Map<String, JsonNode> baseRealmRoles = byName(base.path("roles").path("realm"));
        for (JsonNode role : later.path("roles").path("realm")) {
            String name = role.path("name").asText();
            assertThat(baseRealmRoles).as("%s declares realm role %s, which 003 doesn't", file, name).containsKey(name);
            JsonNode baseRole = baseRealmRoles.get(name);
            assertThat(role.path("description").asText()).as("description of %s in %s", name, file)
                    .isEqualTo(baseRole.path("description").asText());
            assertThat(permissionsOf(role)).as("permissions of %s in %s", name, file)
                    .containsExactlyInAnyOrderElementsOf(permissionsOf(baseRole));
        }

        Map<String, JsonNode> basePermissions = byName(base.path("roles").path("client").path(PERMISSIONS_CLIENT));
        for (JsonNode permission : later.path("roles").path("client").path(PERMISSIONS_CLIENT)) {
            String name = permission.path("name").asText();
            assertThat(basePermissions).as("%s declares permission %s, which 003 doesn't", file, name).containsKey(name);
            assertThat(permission.path("description").asText()).as("description of %s in %s", name, file)
                    .isEqualTo(basePermissions.get(name).path("description").asText());
        }
    }

    static Stream<String> laterMigrations() throws IOException {
        try (Stream<Path> files = Files.list(repositoryFile(MIGRATIONS))) {
            List<String> names = files.map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("\\d{3}-.*\\.json") && name.compareTo("004") >= 0)
                    .sorted()
                    .toList();
            assertThat(names).as("later migrations").isNotEmpty();
            return names.stream().map(name -> MIGRATIONS + "/" + name);
        }
    }

    private static Map<String, JsonNode> byName(JsonNode roles) {
        Map<String, JsonNode> byName = new LinkedHashMap<>();
        roles.forEach(role -> byName.put(role.path("name").asText(), role));
        return byName;
    }

    private static Set<String> permissionsOf(JsonNode role) {
        Set<String> permissions = new LinkedHashSet<>();
        role.path("composites").path("client").path(PERMISSIONS_CLIENT).forEach(p -> permissions.add(p.asText()));
        return permissions;
    }

    /**
     * The migration holds one realm, the export a list of realms.
     */
    private static JsonNode realm(String file) throws IOException {
        JsonNode root = new ObjectMapper().readTree(repositoryFile(file).toFile());
        if (!root.isArray()) {
            return root;
        }
        return StreamSupport.stream(root.spliterator(), false)
                .filter(realm -> REALM.equals(realm.path("realm").asText()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(file + " has no realm " + REALM));
    }

    private static Set<String> names(JsonNode roles) {
        Set<String> names = new LinkedHashSet<>();
        roles.forEach(role -> names.add(role.path("name").asText()));
        return names;
    }

    /**
     * Gradle runs the tests in cf-application, an IDE may run them in the repository root.
     */
    private static Path repositoryFile(String file) {
        Path fromModule = Path.of("..").resolve(file);
        return fromModule.toFile().exists() ? fromModule : Path.of(file);
    }

}
