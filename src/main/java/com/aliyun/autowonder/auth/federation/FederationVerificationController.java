package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.access.SystemAdminService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.context.AutoWonderContext;

import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Objects;

/**
 * A connection is verified only after its actual protocol or directory credential exchange
 * succeeds.
 */
@RestController
@RequestMapping("/api/platform/federation/connections")
public class FederationVerificationController {
    private final SystemAdminService admin;
    private final FederationRegistryService registry;
    private final FederationLoginService login;
    private final DirectoryCredentialAuthenticator directory;

    public FederationVerificationController(
            SystemAdminService admin,
            FederationRegistryService registry,
            FederationLoginService login,
            DirectoryCredentialAuthenticator directory) {
        this.admin = admin;
        this.registry = registry;
        this.login = login;
        this.directory = directory;
    }

    public record Credentials(String username, String password) {}

    public record Verification(Long authenticationVersion, Long testedVersion, boolean verified) {}

    @PostMapping("/{id}/test-login")
    public Result<Map<String, String>> testLogin(@PathVariable Long id) {
        Long administrator = requireAdmin();
        return Result.ok(Map.of("redirectUrl", login.beginLoginTest(id, administrator)));
    }

    @PostMapping("/{id}/test-credentials")
    public Result<Verification> testCredentials(
            @PathVariable Long id, @RequestBody Credentials credentials) {
        Long administrator = requireAdmin();
        login.testDirectoryCredentials(
                id, credentials.username(), credentials.password(), directory, administrator);
        return Result.ok(status(id));
    }

    @GetMapping("/{id}/verification")
    public Result<Verification> verification(@PathVariable Long id) {
        requireAdmin();
        return Result.ok(status(id));
    }

    private Verification status(Long id) {
        FederationConnectionDO c = registry.requireConnection(id);
        return new Verification(
                c.getAuthenticationVersion(),
                c.getTestedVersion(),
                c.getAuthenticationVersion() != null
                        && Objects.equals(c.getAuthenticationVersion(), c.getTestedVersion()));
    }

    private Long requireAdmin() {
        Long user = AutoWonderContext.get().getUserId();
        admin.requireSystemAdmin(user, "验证 SSO 登录方式", "access.admin.federation_denied");
        return user;
    }
}
