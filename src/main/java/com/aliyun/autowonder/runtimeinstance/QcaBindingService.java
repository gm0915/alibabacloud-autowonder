package com.aliyun.autowonder.runtimeinstance;

import com.aliyun.autowonder.common.error.BizException;
import com.aliyun.autowonder.common.error.ErrorCode;
import com.aliyun.autowonder.executor.ExecutorLaunchConfigService;
import com.aliyun.autowonder.executor.dto.CreateExecutorRequest;
import com.aliyun.autowonder.security.crypto.SecretCrypto;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qoder.cloudagents.ManagedClient;
import com.qoder.cloudagents.auth.AuthMode;
import com.qoder.cloudagents.core.CursorPage;
import com.qoder.cloudagents.core.RequestOptions;
import com.qoder.cloudagents.managed.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.net.InetAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.BiFunction;
import java.util.function.Supplier;

@Service
public class QcaBindingService {
    public static final String INTERNATIONAL_API_BASE_URL = "https://api.qoder.com/api/v1/cloud";
    public static final String CHINA_API_BASE_URL = "https://api.qoder.com.cn/api/v1/cloud";
    static final String API_PATH = "/api/v1/cloud";
    static final String BINDING_REF_PREFIX = "qca-binding-";
    static final int SEARCH_PAGE_SIZE = 100, MAX_SEARCH_PAGES = 10;
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private final JdbcTemplate jdbc;
    private final SecretCrypto encryption;
    private final BiFunction<String, String, ManagedClient> clients;
    @Autowired
    public QcaBindingService(JdbcTemplate jdbc, SecretCrypto encryption) {
        this(jdbc, encryption, (pat, apiBaseURL) -> ManagedClient.builder().authMode(AuthMode.PAT).pat(pat)
                .baseUrl(apiBaseURL).build());
    }
    /** {@code clients} receives (pat, apiBaseURL) and must build the SDK client for exactly that base URL. */
    public QcaBindingService(JdbcTemplate jdbc, SecretCrypto encryption, BiFunction<String, String, ManagedClient> clients) {
        this.jdbc = jdbc; this.encryption = encryption; this.clients = clients;
    }
    public record ModelChoice(String id, String name) {}
    public record EnvironmentChoice(String id, String name) {}
    public List<EnvironmentChoice> availableEnvironments(String pat, String region, String customEndpoint) {
        requirePat(pat);
        Endpoint endpoint = endpoint(region, customEndpoint);
        try (ManagedClient client = client(pat, endpoint.apiBaseURL())) {
            var choices = new TreeMap<String, EnvironmentChoice>();
            var ids = new HashSet<String>();
            var cursors = new HashSet<String>();
            var page = client.environments().list(EnvironmentListParams.builder().includeArchived(false).limit(SEARCH_PAGE_SIZE).build(), options(null));
            for (int pages = 1; ; pages++) {
                if (page == null || !page.field("data").isArray() || page.data().size() > SEARCH_PAGE_SIZE
                        || !page.field("has_more").isBoolean()) throw failure("provision_failed");
                for (Environment environment : page.data()) {
                    String id = environment.id(), name = environment.name();
                    if (id != null && id.contains(pat) || name != null && name.contains(pat)) throw failure("provision_failed");
                    if (id == null || !id.matches("[A-Za-z0-9_-]{1,128}")) continue;
                    if (!ids.add(id)) throw failure("provision_failed");
                    var archivedAt = environment.field("archived_at");
                    if (archivedAt.isMissing()) throw failure("provision_failed");
                    if (!archivedAt.isNull()) {
                        if (!archivedAt.isString() || archivedAt.asString().isBlank()) throw failure("provision_failed");
                        continue;
                    }
                    if (name == null || name.isBlank() || name.length() > 512 || name.chars().anyMatch(Character::isISOControl)) name = id;
                    choices.put(id, new EnvironmentChoice(id, name));
                }
                String cursor = page.field("next_page").stringOrNull();
                if (!page.hasNextPage()) {
                    if (page.hasMore() || cursor != null && !cursor.isBlank()) throw failure("provision_failed");
                    return List.copyOf(choices.values());
                }
                if (pages >= MAX_SEARCH_PAGES || cursor == null || cursor.isBlank() || cursor.length() > 2048 || cursor.contains(pat)
                        || cursor.chars().anyMatch(Character::isISOControl) || !cursors.add(cursor)) throw failure("provision_failed");
                page = page.getNextPage();
            }
        } catch (BizException safe) { throw safe; }
        catch (RuntimeException unsafe) { throw failure("provision_failed"); }
    }
    private static String selectedResourceId(String id, String pat) {
        if (id == null || id.isEmpty()) return null;
        if (!id.matches("[A-Za-z0-9_-]{1,128}") || id.contains(pat)) throw failure("config_invalid");
        return id;
    }
    private static List<String> selectedVaultIds(List<String> ids, String pat) {
        if (ids == null || ids.isEmpty()) return null;
        if (ids.size() > 20) throw failure("config_invalid");
        var seen = new HashSet<String>();
        for (String id : ids) {
            if (selectedResourceId(id, pat) == null || !seen.add(id)) throw failure("config_invalid");
        }
        return List.copyOf(ids);
    }
    private static List<String> readSelectedVaultIds(ObjectNode secret, String pat) {
        var value = secret.get("selectedVaultIds");
        if (value == null || value.isNull()) return null;
        if (!value.isArray()) throw failure("config_invalid");
        var ids = new ArrayList<String>();
        for (var id : value) {
            if (!id.isTextual()) throw failure("config_invalid");
            ids.add(id.asText());
        }
        return selectedVaultIds(ids, pat);
    }
    public record ModelCatalogRequest(
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY) String providerPat,
            String providerRegion, String providerEndpoint) {
        @Override public String toString() { return "QcaModelCatalogRequest[REDACTED]"; }
    }
    public List<ModelChoice> availableModels(String pat, String region, String customEndpoint) {
        requirePat(pat);
        Endpoint endpoint = endpoint(region, customEndpoint);
        try (ManagedClient client = client(pat, endpoint.apiBaseURL())) {
            return modelChoices(client, pat);
        } catch (BizException safe) { throw safe; }
        catch (RuntimeException unsafe) { throw failure("provision_failed"); }
    }
    public List<ModelChoice> availableModelsForBinding(com.aliyun.autowonder.executor.ExecutorDO binding) {
        try {
            var credentials = credentialsForBinding(binding, ProviderBindingPolicy.identity(binding));
            try (ManagedClient client = client(credentials.pat(), credentials.apiBaseURL())) {
                return modelChoices(client, credentials.pat());
            }
        } catch (BizException safe) { throw safe; }
        catch (SecurityException unavailable) { throw failure("recovery_required"); }
        catch (RuntimeException unsafe) { throw failure("provision_failed"); }
    }
    private List<ModelChoice> modelChoices(ManagedClient client, String pat) {
        var choices = new TreeMap<String, ModelChoice>();
        for (Model model : client.models().list(options(null)).data()) {
            if (!Boolean.TRUE.equals(model.isEnabled()) || model.id() == null || !model.id().matches("[A-Za-z0-9_.:/+-]{1,200}")) continue;
            String name = model.displayName();
            if (name == null || name.isBlank() || name.length() > 512 || name.chars().anyMatch(Character::isISOControl)) name = model.id();
            if (model.id().contains(pat) || name.contains(pat)) throw failure("provision_failed");
            choices.putIfAbsent(model.id(), new ModelChoice(model.id(), name));
        }
        return List.copyOf(choices.values());
    }
    private static void requirePat(String pat) {
        if (pat == null || pat.isBlank() || !pat.equals(pat.trim()) || pat.length() > 8192 || pat.chars().anyMatch(Character::isISOControl))
            throw failure("pat_required");
    }
    /** Region, normalized SDK base URL and (custom only) display host[:port]. All three are non-secret. */
    public record Endpoint(String region, String apiBaseURL, String host) {}
    public record Provisioned(String credentialRef, ProviderBindingPolicy.ProviderConfig providerIdentity,
            String model, String requestSha256, Endpoint endpoint) {
        @Override public String toString() { return "QcaProvisioned[REDACTED]"; }
    }
    /** Selected environment configuration is separate from ignored legacy resource IDs. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProviderCredentials(String pat, String apiBaseURL,
            @JsonProperty("agentId") String legacyAgentId, @JsonProperty("environmentId") String legacyEnvironmentId,
            String selectedEnvironmentId, String selectedTunnelId, List<String> selectedVaultIds) {
        public ProviderCredentials {
            selectedVaultIds = selectedVaultIds == null ? null : List.copyOf(selectedVaultIds);
        }
        public ProviderCredentials(String pat, String apiBaseURL) { this(pat, apiBaseURL, null, null, null, null, null); }
        public ProviderCredentials(String pat, String apiBaseURL, String legacyAgentId, String legacyEnvironmentId, String selectedEnvironmentId) {
            this(pat, apiBaseURL, legacyAgentId, legacyEnvironmentId, selectedEnvironmentId, null, null);
        }
        @Override public String toString() { return "QcaProviderCredentials[REDACTED]"; }
    }

    /** Resolves the user's region choice; a {@code null} region keeps the original international default. */
    public static Endpoint endpoint(String region, String customEndpoint) {
        String chosen = region == null ? "international" : region;
        switch (chosen) {
            case "international", "china" -> {
                if (customEndpoint != null) throw failure("endpoint_invalid");
                return new Endpoint(chosen, "china".equals(chosen) ? CHINA_API_BASE_URL : INTERNATIONAL_API_BASE_URL, null);
            }
            case "custom" -> { return customEndpoint(customEndpoint); }
            default -> throw failure("endpoint_invalid");
        }
    }
    private static Endpoint customEndpoint(String value) {
        if (value == null || value.isEmpty() || value.length() > 2048
                || value.chars().anyMatch(c -> c <= 0x20 || c >= 0x7f || c == '\\' || c == '%' || c == '@' || c == '?' || c == '#'))
            throw failure("endpoint_invalid");
        URI uri;
        try { uri = new URI(value); } catch (java.net.URISyntaxException invalid) { throw failure("endpoint_invalid"); }
        String host = uri.getHost();
        if (!uri.isAbsolute() || uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme()) || host == null || host.isEmpty()
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535 || uri.getRawAuthority().endsWith(":"))
            throw failure("endpoint_invalid");
        host = host.toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        requirePublicHost(host);
        String path = uri.getRawPath() == null ? "" : uri.getRawPath();
        if (!path.isEmpty() && !path.matches("(/[A-Za-z0-9._~-]*)+")) throw failure("endpoint_invalid");
        while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        for (String segment : path.split("/", -1))
            if (".".equals(segment) || "..".equals(segment)) throw failure("endpoint_invalid");
        if (path.contains("//")) throw failure("endpoint_invalid");
        if (!path.endsWith(API_PATH)) path = path + API_PATH;
        String authority = host + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
        String apiBaseURL = "https://" + authority + path;
        if (apiBaseURL.length() > 2048) throw failure("endpoint_invalid");
        return new Endpoint("custom", apiBaseURL, authority);
    }
    /** SSRF guard: the platform sends the PAT to this host. IP literals are parsed locally and never resolved. */
    private static void requirePublicHost(String host) {
        if (host.isEmpty() || host.equals("localhost") || host.endsWith(".localhost") || host.equals("metadata")
                || host.equals("metadata.google.internal")) throw failure("endpoint_invalid");
        InetAddress address = null;
        try {
            if (host.startsWith("[")) {
                if (!host.endsWith("]") || !host.substring(1, host.length() - 1).matches("[0-9a-f:.]+")) throw failure("endpoint_invalid");
                address = InetAddress.getByName(host.substring(1, host.length() - 1));
            } else if (host.matches("[0-9.]+")) {
                // Octal, short and integer IPv4 spellings are ambiguous across resolvers.
                if (!host.matches("(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1[0-9]{2}|[1-9]?[0-9])){3}"))
                    throw failure("endpoint_invalid");
                address = InetAddress.getByName(host);
            } else if (host.matches(".*\\.[0-9]+") || host.matches("(.*\\.)?0x[0-9a-f]*(\\..*)?")) {
                throw failure("endpoint_invalid"); // numeric TLDs and hex labels are IPv4 spellings, not DNS names
            }
        } catch (java.net.UnknownHostException invalid) { throw failure("endpoint_invalid"); }
        if (address == null) return;
        if (address instanceof java.net.Inet6Address v6) {
            byte[] raw = v6.getAddress();
            boolean compatible = true;
            for (int i = 0; i < 12; i++) if (raw[i] != 0) { compatible = false; break; }
            if (compatible && !(raw[12] == 0 && raw[13] == 0 && raw[14] == 0)) {
                try { address = InetAddress.getByAddress(Arrays.copyOfRange(raw, 12, 16)); } // ::a.b.c.d
                catch (java.net.UnknownHostException impossible) { throw failure("endpoint_invalid"); }
            } else if ((raw[0] & 0xff) == 0xfd && raw[1] == 0 && (raw[2] & 0xff) == 0x0e && (raw[3] & 0xff) == 0xc2) {
                throw failure("endpoint_invalid"); // fd00:ec2::/32 instance metadata
            }
        }
        if (address.isLoopbackAddress() || address.isLinkLocalAddress() || address.isAnyLocalAddress()
                || address.isMulticastAddress()) throw failure("endpoint_invalid");
        byte[] raw = address.getAddress();
        if (raw.length == 4 && ((raw[0] & 0xff) == 0 // 0.0.0.0/8
                || (raw[0] & 0xff) == 100 && (raw[1] & 0xff) == 100 && (raw[2] & 0xff) == 100 && (raw[3] & 0xff) == 200)) // Alibaba Cloud metadata
            throw failure("endpoint_invalid");
    }

    public Provisioned provision(long tenant, long runtime, long agent, String request,
            CreateExecutorRequest executor, String pat, String region, String customEndpoint, String providerEnvironmentId) {
        return provision(tenant, runtime, agent, request, executor, pat, region, customEndpoint, providerEnvironmentId, null, null);
    }
    public Provisioned provision(long tenant, long runtime, long agent, String request,
            CreateExecutorRequest executor, String pat, String region, String customEndpoint, String providerEnvironmentId,
            String providerTunnelId, List<String> providerVaultIds) {
        ExecutorLaunchConfigService.resolveManagedQca(executor);
        if (tenant <= 0 || runtime <= 0 || agent <= 0 || request == null || !request.matches("[A-Za-z0-9_-]{1,128}"))
            throw failure("request_changed");
        requirePat(pat);
        String selectedEnvironment = selectedResourceId(providerEnvironmentId, pat);
        String selectedTunnel = selectedResourceId(providerTunnelId, pat);
        List<String> selectedVaults = selectedVaultIds(providerVaultIds, pat);
        Endpoint endpoint = endpoint(region, customEndpoint);
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw failure("provision_failed");
        if (!new QcaSchemaCapability().detect(jdbc.getDataSource()))
            throw BizException.keyed(ErrorCode.PARAM_INVALID, "runtime.qca.provision_failed", null,
                    "Managed QCA schema is not ready; apply V134__qca_binding_credentials.sql");
        String owner = UUID.randomUUID().toString();
        try {
            ObjectNode initial = JSON.createObjectNode().put("pat", pat).put("nonce", UUID.randomUUID().toString());
            String authority = "aw-qca:" + UUID.randomUUID();
            initial.put("authorityRef", authority).put("tenantId", tenant).put("runtimeInstanceId", runtime)
                    .put("region", endpoint.region()).put("apiBaseURL", endpoint.apiBaseURL());
            if (selectedEnvironment != null) initial.put("selectedEnvironmentId", selectedEnvironment);
            if (selectedTunnel != null) initial.put("selectedTunnelId", selectedTunnel);
            if (selectedVaults != null) initial.set("selectedVaultIds", JSON.valueToTree(selectedVaults));
            String hash = requestHash(agent, executor, pat, endpoint, initial.path("nonce").asText(), selectedEnvironment, selectedTunnel, selectedVaults);
            try {
                jdbc.update("INSERT INTO qca_binding_provision (tenant_id,runtime_instance_id,request_id,request_sha256,authority_ref,credential_ref,stage) VALUES (?,?,?,?,?,?,'NEW')",
                        tenant, runtime, request, hash, authority, encrypt(initial));
            } catch (DuplicateKeyException replay) { /* Existing encrypted request is the sole authority. */ }
            var row = row(tenant, runtime, request);
            // A retired request discarded its credential authority; it is never provisioned again.
            if (Set.of("RETIRING", "FINALIZED", "RETIRED").contains(Objects.toString(row.get("stage"), ""))) throw failure("request_changed");
            ObjectNode secret = decrypt(row.get("credential_ref").toString());
            hash = requestHash(agent, executor, pat, endpoint, secret.path("nonce").asText(), selectedEnvironment, selectedTunnel, selectedVaults);
            if (!java.security.MessageDigest.isEqual(hash.getBytes(StandardCharsets.UTF_8), row.get("request_sha256").toString().getBytes(StandardCharsets.UTF_8)))
                throw failure("request_changed");
            // The claim serializes concurrent same-request saves: one validation and one COMPLETE write.
            if (jdbc.update("UPDATE qca_binding_provision SET claim_owner=?,claim_until=? WHERE tenant_id=? AND runtime_instance_id=? AND request_id=? AND stage IN ('NEW','COMPLETE') AND (claim_owner IS NULL OR claim_until<?)",
                    owner, System.currentTimeMillis() + 300_000, tenant, runtime, request, System.currentTimeMillis()) != 1)
                throw failure("recovery_required");
            // Read again after the CAS: another process may have completed between the first read and claim.
            row = row(tenant, runtime, request);
            if (Set.of("RETIRING", "FINALIZED", "RETIRED").contains(Objects.toString(row.get("stage"), ""))) throw failure("request_changed");
            secret = decrypt(row.get("credential_ref").toString());
            if ("COMPLETE".equals(row.get("stage"))) return result(row, secret);
            if (!"NEW".equals(row.get("stage"))) throw failure("recovery_required");
            try (ManagedClient client = client(pat, endpoint.apiBaseURL())) {
                String model = executor.getModel() == null ? "auto" : executor.getModel();
                if (selectedEnvironment != null) {
                    Environment environment = client.environments().retrieve(selectedEnvironment, options(null));
                    if (environment == null || !environment.field("id").isString() || !selectedEnvironment.equals(environment.id())
                            || environment.field("archived_at").isMissing() || !environment.field("archived_at").isNull()) throw failure("provision_failed");
                }
                if (selectedVaults != null) {
                    for (String vaultId : selectedVaults) {
                        Vault vault = client.vaults().retrieve(vaultId, options(null));
                        if (vault == null || !vaultId.equals(vault.id())) throw failure("provision_failed");
                    }
                }
                secret.put("model", model);
            }
            save(tenant, runtime, request, owner, "COMPLETE", secret);
            return result(row(tenant, runtime, request), secret);
        } catch (BizException safe) { throw safe; }
        catch (RuntimeException unsafe) {
            // SDK errors can include response bodies/headers. Do not log, retain a cause, or serialize them.
            throw failure("provision_failed");
        } finally {
            jdbc.update("UPDATE qca_binding_provision SET claim_owner=NULL,claim_until=0 WHERE tenant_id=? AND runtime_instance_id=? AND request_id=? AND claim_owner=? AND stage IN ('NEW','COMPLETE')", tenant, runtime, request, owner);
        }
    }
    private Map<String,Object> row(long tenant, long runtime, String request) {
        return jdbc.queryForMap("SELECT * FROM qca_binding_provision WHERE tenant_id=? AND runtime_instance_id=? AND request_id=?", tenant, runtime, request);
    }
    private void save(long tenant, long runtime, String request, String owner, String stage, ObjectNode secret) {
        if (jdbc.update("UPDATE qca_binding_provision SET credential_ref=?,stage=? WHERE tenant_id=? AND runtime_instance_id=? AND request_id=? AND stage='NEW' AND claim_owner=? AND claim_until>?",
                encrypt(secret), stage, tenant, runtime, request, owner, System.currentTimeMillis()) != 1) throw failure("recovery_required");
    }
    private ManagedClient client(String pat, String apiBaseURL) {
        try { return clients.apply(pat, apiBaseURL); }
        catch (RuntimeException unsafe) { throw failure("provision_failed"); }
    }
    private String encrypt(ObjectNode secret) {
        String ref;
        try { ref = encryption.encrypt(secret.toString()); }
        catch (RuntimeException unsafe) { throw failure("provision_failed"); }
        if (ref == null || !ref.startsWith("enc:v1:") || ref.contains(secret.path("pat").asText())) throw failure("provision_failed");
        return ref;
    }
    private ObjectNode decrypt(String ref) {
        if (ref == null || !ref.startsWith("enc:v1:")) throw failure("provision_failed");
        try { return (ObjectNode) JSON.readTree(encryption.decrypt(ref)); }
        catch (Exception unsafe) { throw failure("provision_failed"); }
    }
    private static String requestHash(long agent, CreateExecutorRequest executor, String pat, Endpoint endpoint, String nonce, String selectedEnvironmentId,
            String selectedTunnelId, List<String> selectedVaultIds) {
        try {
            var mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(nonce.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            var payload = new HashMap<String, Object>(Map.of("agentId", agent, "executor", executor, "pat", pat,
                    "region", endpoint.region(), "apiBaseURL", endpoint.apiBaseURL()));
            // Omitted selections preserve the durable fingerprint of pre-selection bindings.
            if (selectedEnvironmentId != null) payload.put("selectedEnvironmentId", selectedEnvironmentId);
            if (selectedTunnelId != null) payload.put("selectedTunnelId", selectedTunnelId);
            if (selectedVaultIds != null) payload.put("selectedVaultIds", selectedVaultIds);
            return HexFormat.of().formatHex(mac.doFinal(JSON.writeValueAsBytes(payload)));
        } catch (Exception unsafe) { throw failure("provision_failed"); }
    }
    /** Shared runtime contract: every per-dispatch cloud resource carries {source:"autowonder", binding_key:this}. */
    static String bindingKey(String authorityRef) { return ManagedBindingConfiguration.sha256(authorityRef); }
    /** Environment reference of a config-only binding; it is not a cloud environment id (none exists). */
    static String bindingRef(String authorityRef) { return BINDING_REF_PREFIX + bindingKey(authorityRef).substring(0, 32); }
    private Provisioned result(Map<String,Object> row, ObjectNode secret) {
        String authority = row.get("authority_ref").toString();
        String model = secret.path("model").asText("");
        if (model.isBlank() || !authority.equals(secret.path("authorityRef").asText())) throw failure("recovery_required");
        String region = secret.path("region").asText("international");
        String apiBaseURL = secret.path("apiBaseURL").asText(INTERNATIONAL_API_BASE_URL);
        var endpoint = endpoint(region, "custom".equals(region) ? apiBaseURL : null);
        if (!endpoint.apiBaseURL().equals(apiBaseURL)) throw failure("recovery_required");
        return new Provisioned(row.get("credential_ref").toString(), new ProviderBindingPolicy.ProviderConfig("qca", authority,
                new ManagedProtocol.EnvironmentRef("remote", bindingRef(authority), List.of("task", "conversation")), "v1"), model,
                row.get("request_sha256").toString(), endpoint);
    }
    /** Presentation-only snapshot read; mutation callers must use requireActiveForUpdate instead. */
    static boolean retirementBlocked(JdbcTemplate jdbc, com.aliyun.autowonder.executor.ExecutorDO binding) {
        if (binding == null || !"managed".equals(binding.getManagementMode()) || !"qca".equals(binding.getProviderId())) return false;
        var rows = jdbc.queryForList("SELECT p.stage FROM executor e JOIN qca_binding_provision p ON p.tenant_id=e.tenant_id AND p.runtime_instance_id=e.runtime_instance_id AND p.request_id=e.runtime_binding_request_id WHERE e.tenant_id=? AND e.id=? AND e.is_deleted=0", binding.getTenantId(), binding.getId());
        return rows.size() != 1 || !"COMPLETE".equals(rows.get(0).get("stage"));
    }
    /** Current provision read for mutation callers already holding runtime->binding locks. */
    public static void requireActiveForUpdate(JdbcTemplate jdbc, com.aliyun.autowonder.executor.ExecutorDO binding) {
        if (binding == null || !"managed".equals(binding.getManagementMode()) || !"qca".equals(binding.getProviderId())) return;
        var rows = jdbc.queryForList("SELECT p.stage FROM executor e JOIN qca_binding_provision p ON p.tenant_id=e.tenant_id AND p.runtime_instance_id=e.runtime_instance_id AND p.request_id=e.runtime_binding_request_id WHERE e.tenant_id=? AND e.id=? AND e.is_deleted=0 FOR UPDATE", binding.getTenantId(), binding.getId());
        if (rows.size() != 1 || !"COMPLETE".equals(rows.get(0).get("stage"))) throw failure("recovery_required");
    }
    /** Only called after current tenant/runtime/config/generation checks in the private auth channel. */
    public ProviderCredentials credentialsForBinding(com.aliyun.autowonder.executor.ExecutorDO binding, ProviderBindingPolicy.ProviderConfig identity) {
        var rows = jdbc.queryForList("SELECT e.provider_credential_ref FROM executor e JOIN qca_binding_provision p ON p.tenant_id=e.tenant_id AND p.runtime_instance_id=e.runtime_instance_id AND p.request_id=e.runtime_binding_request_id AND p.request_sha256=e.runtime_binding_request_sha256 AND p.stage='COMPLETE' WHERE e.tenant_id=? AND e.runtime_instance_id=? AND e.id=? AND e.config_version=? AND e.worker_generation=? AND e.management_mode='managed' AND e.provider_id='qca' AND e.is_deleted=0",
                binding.getTenantId(), binding.getRuntimeInstanceId(), binding.getId(), binding.getConfigVersion(), binding.getWorkerGeneration());
        if (rows.size() != 1 || rows.get(0).get("provider_credential_ref") == null) throw new SecurityException("QCA credential authority unavailable");
        ObjectNode value;
        try { value = decrypt(rows.get(0).get("provider_credential_ref").toString()); }
        catch (BizException unavailable) { throw new SecurityException("QCA credential authority unavailable"); }
        String authority = value.path("authorityRef").asText("");
        String legacyAgent = text(value, "agentId"), legacyEnvironment = text(value, "environmentId");
        String opaque = identity == null || identity.environmentRef() == null ? null : identity.environmentRef().opaqueId();
        // Config-only bindings use the derived ref; legacy eager bindings keep their persisted cloud environment id.
        boolean derived = opaque != null && !authority.isBlank() && opaque.equals(bindingRef(authority));
        boolean legacy = opaque != null && legacyEnvironment != null && opaque.equals(legacyEnvironment);
        if (identity == null || authority.isBlank() || !authority.equals(identity.accountScopeRef())
                || binding.getTenantId() != value.path("tenantId").asLong() || binding.getRuntimeInstanceId() != value.path("runtimeInstanceId").asLong()
                || !"qca".equals(identity.providerId()) || !(derived || legacy) || legacy && legacyAgent == null
                || value.path("pat").asText().isBlank()) throw new SecurityException("QCA credential authority unavailable");
        String apiBaseURL = value.path("apiBaseURL").asText(INTERNATIONAL_API_BASE_URL);
        String selected = text(value, "selectedEnvironmentId");
        if (selected != null && (!selected.matches("[A-Za-z0-9_-]{1,128}") || selected.contains(value.path("pat").asText())))
            throw new SecurityException("QCA credential authority unavailable");
        try {
            String selectedTunnel = selectedResourceId(text(value, "selectedTunnelId"), value.path("pat").asText());
            List<String> selectedVaults = readSelectedVaultIds(value, value.path("pat").asText());
            return new ProviderCredentials(value.path("pat").asText(), apiBaseURL, legacy ? legacyAgent : null,
                    legacy ? legacyEnvironment : null, selected, selectedTunnel, selectedVaults);
        } catch (BizException invalid) { throw new SecurityException("QCA credential authority unavailable"); }
    }
    private static String text(ObjectNode value, String field) {
        String text = value.path(field).asText("");
        return text.isBlank() ? null : text;
    }
    /** Cleans owned leftovers under an exact durable retirement pin. Partial/UNKNOWN cleanup never releases it. */
    public void retire(ProviderBindingPolicy.QcaRetirement retirement) {
        if (retirement == null) throw failure("retire_failed");
        var binding = retirement.binding();
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive())
            throw failure("retire_failed");
        try {
            retirement.requireCurrent(jdbc, "RETIRING");
            var rows = jdbc.queryForList("SELECT provider_credential_ref,runtime_instance_id,runtime_binding_request_id,runtime_binding_request_sha256 FROM executor WHERE tenant_id=? AND id=? AND management_mode='managed' AND provider_id='qca' AND is_deleted=0",
                    binding.getTenantId(), binding.getId());
            if (rows.size() != 1 || rows.get(0).get("provider_credential_ref") == null) throw failure("retire_failed");
            var row = rows.get(0);
            if (!(row.get("runtime_instance_id") instanceof Number runtime) || row.get("runtime_binding_request_id") == null)
                throw failure("retire_failed");
            ObjectNode secret = decryptForRetire(row.get("provider_credential_ref").toString());
            if (secret.path("tenantId").asLong() != binding.getTenantId() || secret.path("runtimeInstanceId").asLong() != runtime.longValue())
                throw failure("retire_failed");
            String pat = secret.path("pat").asText(""), authority = secret.path("authorityRef").asText("");
            String agentId = text(secret, "agentId"), environmentId = text(secret, "environmentId");
            var identity = ProviderBindingPolicy.identity(binding);
            if (pat.isBlank() || authority.isBlank() || identity == null || !"qca".equals(identity.providerId())
                    || !authority.equals(identity.accountScopeRef())
                    || !(identity.environmentRef().opaqueId().equals(bindingRef(authority))
                        || agentId != null && identity.environmentRef().opaqueId().equals(environmentId))) throw failure("retire_failed");
            String selectedEnvironment = text(secret, "selectedEnvironmentId");
            List<String> selectedVaults = readSelectedVaultIds(secret, pat);
            if (selectedEnvironment != null && (!selectedEnvironment.matches("[A-Za-z0-9_-]{1,128}") || selectedEnvironment.contains(pat))) throw failure("retire_failed");
            String apiBaseURL = secret.path("apiBaseURL").asText(INTERNATIONAL_API_BASE_URL);
            var owned = Map.of("source", "autowonder", "binding_key", bindingKey(authority));
            // A legacy eager pair is owned by its original creation request metadata.
            var legacyOwned = new HashMap<String,String>();
            legacyOwned.put("source", "autowonder");
            legacyOwned.put("request_key", ManagedBindingConfiguration.sha256(binding.getTenantId() + ":" + runtime.longValue() + ":" + row.get("runtime_binding_request_id")));
            if (row.get("runtime_binding_request_sha256") != null) legacyOwned.put("payload_key", row.get("runtime_binding_request_sha256").toString());
            ManagedClient client;
            try { client = clients.apply(pat, apiBaseURL); } catch (RuntimeException unsafe) { throw failure("retire_failed"); }
            try (client) {
                // Read and verify every owned resource before the first write. Chosen environments are borrowed,
                // even if their metadata collides with our binding_key or the old eager environment id.
                List<Session> sessions = collect(guarded(retirement, () -> client.sessions().search(SessionSearchParams.builder().metadata(owned)
                        .includeArchived(true).limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement);
                for (Session session : sessions) requireRetireOwned(session.id(), textMetadata(session.metadata()), owned);
                List<FileMetadata> files = collect(guarded(retirement, () -> client.files().search(FileSearchParams.builder().metadata(owned)
                        .limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement);
                for (FileMetadata file : files) requireRetireOwned(file.id(), textMetadata(file.metadata()), owned);
                List<Environment> environments = collect(guarded(retirement, () -> client.environments().search(EnvironmentSearchParams.builder().metadata(owned)
                        .limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement).stream()
                        .filter(e -> (selectedEnvironment == null || !selectedEnvironment.equals(e.id())) && e.archivedAt() == null).toList();
                for (Environment environment : environments) requireRetireOwned(environment.id(), environment.metadata(), owned);
                List<Agent> agents = collect(guarded(retirement, () -> client.agents().search(AgentSearchParams.builder().metadata(owned)
                        .limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement);
                for (Agent agent : agents) requireRetireOwned(agent.id(), agent.metadata(), owned);
                List<Skill> skills = collect(guarded(retirement, () -> client.skills().search(SkillSearchParams.builder().metadata(owned)
                        .limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement);
                for (Skill skill : skills) requireRetireOwned(skill.id(), textMetadata(skill.metadata()), owned);
                List<Vault> vaults = collect(guarded(retirement, () -> client.vaults().search(VaultSearchParams.builder().metadata(owned)
                        .limit(SEARCH_PAGE_SIZE).build(), options(null))), retirement).stream()
                        .filter(v -> selectedVaults == null || !selectedVaults.contains(v.id())).toList();
                for (Vault vault : vaults) requireRetireOwned(vault.id(), textMetadata(vault.metadata()), owned);
                Agent legacyAgent = agentId == null ? null : guarded(retirement, () -> absentOnNotFound(() -> client.agents().retrieve(agentId, options(null))));
                if (legacyAgent != null) requireExactOwned(agentId, legacyAgent.id(), legacyAgent.metadata(), legacyOwned);
                Environment legacyEnvironment = environmentId == null || environmentId.equals(selectedEnvironment) ? null : guarded(retirement, () -> absentOnNotFound(() -> client.environments().retrieve(environmentId, options(null))));
                if (legacyEnvironment != null) requireExactOwned(environmentId, legacyEnvironment.id(), legacyEnvironment.metadata(), legacyOwned);

                for (Session session : sessions) guarded(retirement, () -> absentOnNotFound(() -> client.sessions().delete(session.id(), options(null))));
                for (FileMetadata file : files) guarded(retirement, () -> absentOnNotFound(() -> client.files().delete(file.id(), options(null))));
                for (Vault vault : vaults) guarded(retirement, () -> absentOnNotFound(() -> client.vaults().delete(vault.id(), options(null))));
                for (Environment environment : environments) deleteOrArchive(client, environment, retirement);
                for (Agent agent : agents) archive(client, agent, retirement);
                for (Skill skill : skills) guarded(retirement, () -> absentOnNotFound(() -> client.skills().delete(skill.id(), options(null))));
                if (legacyAgent != null) archive(client, legacyAgent, retirement);
                if (legacyEnvironment != null) deleteOrArchive(client, legacyEnvironment, retirement);
            }
            retirement.requireCurrent(jdbc, "RETIRING");
            if (jdbc.update("UPDATE qca_binding_provision SET stage='FINALIZED' WHERE tenant_id=? AND runtime_instance_id=? AND request_id=? AND stage='RETIRING' AND claim_owner=?", binding.getTenantId(), binding.getRuntimeInstanceId(), retirement.request(), retirement.owner()) != 1)
                throw failure("retire_failed");
        } catch (BizException safe) { throw safe; }
        catch (RuntimeException unsafe) {
            // SDK errors can include response bodies/headers. Do not log, retain a cause, or serialize them.
            throw failure("retire_failed");
        }
    }
    private <T> T guarded(ProviderBindingPolicy.QcaRetirement retirement, Supplier<T> call) {
        retirement.requireCurrent(jdbc, "RETIRING"); return call.get();
    }
    private void archive(ManagedClient client, Agent agent, ProviderBindingPolicy.QcaRetirement retirement) {
        if (agent.archivedAt() != null) return;
        Agent archived = guarded(retirement, () -> absentOnNotFound(() -> client.agents().archive(agent.id(), options(null))));
        if (archived != null && archived.archivedAt() == null) throw failure("retire_failed");
    }
    private void deleteOrArchive(ManagedClient client, Environment environment, ProviderBindingPolicy.QcaRetirement retirement) {
        try { guarded(retirement, () -> client.environments().delete(environment.id(), options(null))); }
        catch (RuntimeException rejected) {
            int status = status(rejected);
            if (status == 404) return;
            if (status != 409) throw rejected;
            // Referenced environments cannot be deleted; QCA requires archiving them instead.
            if (environment.archivedAt() != null) return;
            Environment archived = guarded(retirement, () -> absentOnNotFound(() -> client.environments().archive(environment.id(), options(null))));
            if (archived != null && archived.archivedAt() == null) throw failure("retire_failed");
        }
    }
    /** Bounded pagination; an unfinished listing fails closed so the PAT is never discarded with leftovers. */
    private <T, P extends CursorPage<T, P>> List<T> collect(P first, ProviderBindingPolicy.QcaRetirement retirement) {
        var all = new ArrayList<T>();
        P page = first;
        for (int pages = 1; ; pages++) {
            if (page == null || page.data() == null) throw failure("retire_failed");
            all.addAll(page.data());
            if (!page.hasNextPage()) {
                if (page.hasMore()) throw failure("retire_failed");
                return all;
            }
            if (pages >= MAX_SEARCH_PAGES) throw failure("retire_failed");
            P current = page;
            page = guarded(retirement, current::getNextPage);
        }
    }
    private static Map<String,String> textMetadata(Map<String, com.qoder.cloudagents.core.JsonValue> values) {
        if (values == null) return null;
        var text = new HashMap<String,String>();
        values.forEach((key, value) -> { if (value != null && value.isString()) text.put(key, value.asString()); });
        return text;
    }
    private ObjectNode decryptForRetire(String ref) {
        if (!ref.startsWith("enc:v1:")) throw failure("retire_failed");
        try { return (ObjectNode) JSON.readTree(encryption.decrypt(ref)); }
        catch (Exception unsafe) { throw failure("retire_failed"); }
    }
    private static void requireRetireOwned(String id, Map<String,String> actual, Map<String,String> expected) {
        if (id == null || id.isBlank() || id.length() > 1024 || id.chars().anyMatch(Character::isISOControl)
                || actual == null || !actual.entrySet().containsAll(expected.entrySet())) throw failure("retire_failed");
    }
    private static void requireExactOwned(String expectedId, String id, Map<String,String> actual, Map<String,String> expected) {
        if (!expectedId.equals(id)) throw failure("retire_failed");
        requireRetireOwned(id, actual, expected);
    }
    private static <T> T absentOnNotFound(Supplier<T> read) {
        try { return read.get(); }
        catch (RuntimeException rejected) { if (status(rejected) == 404) return null; throw rejected; }
    }
    private static int status(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause())
            if (t instanceof com.qoder.cloudagents.errors.ApiStatusException status) return status.statusCode();
        return -1;
    }
    static RequestOptions options(String key) {
        var builder = RequestOptions.builder().maxRetries(0).totalTimeout(Duration.ofSeconds(30));
        if (key != null) builder.idempotencyKey(key);
        return builder.build();
    }
    static BizException failure(String key) {
        return BizException.keyed(ErrorCode.PARAM_INVALID, "runtime.qca." + key, null, "Managed QCA request could not be completed");
    }
}
