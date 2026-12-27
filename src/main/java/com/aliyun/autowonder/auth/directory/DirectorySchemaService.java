package com.aliyun.autowonder.auth.directory;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.*;

import javax.naming.Context;
import javax.naming.directory.DirContext;
import javax.naming.ldap.InitialLdapContext;
import javax.naming.ldap.StartTlsRequest;
import javax.naming.ldap.StartTlsResponse;

/** 元数据只取真实授权响应/LDAP schema；不以数据库列或未知字段推测可读性。 */
@Service
public class DirectorySchemaService {
    private final DirectorySchemaDao dao;
    private final DirectoryConfigurationService configs;
    private final DirectorySourceService sources;

    public DirectorySchemaService(
            DirectorySchemaDao dao,
            DirectoryConfigurationService configs,
            DirectorySourceService sources) {
        this.dao = dao;
        this.configs = configs;
        this.sources = sources;
    }

    public Map<String, Object> current(Long sourceId) {
        sources.findRequired(sourceId);
        var config = configs.required(sourceId);
        var row = dao.find(sourceId);
        if (row == null
                || !Objects.equals(
                        ((Number) row.get("config_version")).longValue(), config.getVersion()))
            throw DirectoryMappingService.invalid();
        return Map.of(
                "sourceId",
                sourceId,
                "version",
                config.getVersion(),
                "schema",
                JSON.parseObject(row.get("schema_json").toString()),
                "checkedAt",
                row.get("checked_at"));
    }

    public Map<String, Object> inspect(
            DirectorySourceDO source, DirectoryConfigurationDO config, DirectoryPullResult pulled) {
        Map<String, String> paths = new TreeMap<>();
        if (pulled != null) for (var user : pulled.users().values()) collect(user, "", paths, 0);
        List<Map<String, Object>> fields = new ArrayList<>();
        for (var entry : paths.entrySet())
            fields.add(
                    Map.of(
                            "sourcePath",
                            entry.getKey(),
                            "type",
                            entry.getValue(),
                            "readable",
                            true,
                            "evidence",
                            "AUTHORIZED_RESPONSE"));
        List<String> incremental =
                "SCIM".equals(source.getSourceType())
                        ? List.of("PUSH")
                        : List.of("FULL", "EVENT_REREAD");
        if (Set.of("LDAP", "AD").contains(source.getSourceType())) {
            var ldap = ldapDefinitions(configs.config(config), configs.secret(config));
            fields.addAll(ldap.fields());
            incremental = ldap.modes();
        }
        if ("SCIM".equals(source.getSourceType()))
            for (String path :
                    List.of(
                            "id",
                            "userName",
                            "externalId",
                            "name.formatted",
                            "emails[type eq \"work\"].value",
                            "phoneNumbers[primary].value",
                            ScimService.ENTERPRISE + ":manager.value",
                            DirectoryLoginSubjectService.EXTENSION + ":stableSubject"))
                fields.add(
                        Map.of(
                                "sourcePath",
                                path,
                                "type",
                                "string",
                                "readable",
                                true,
                                "evidence",
                                "SERVER_SCHEMA"));
        return Map.of(
                "fields",
                fields,
                "sourceType",
                source.getSourceType(),
                "extensionPolicy",
                "PRESERVE_AUTHORIZED_RAW_VALUES",
                "incrementalCapabilities",
                Map.of(
                        "modes",
                        incremental,
                        "deletionDetection",
                        Set.of("LDAP", "AD").contains(source.getSourceType())
                                ? "FULL_RECONCILE"
                                : "AUTHENTICATED_EVENT_AND_FULL_RECONCILE"));
    }

    public void cache(Long id, Long version, Map<String, Object> metadata) {
        dao.save(id, version, JSON.toJSONString(metadata));
    }

    private void collect(Object value, String path, Map<String, String> fields, int depth) {
        if (depth > 16 || fields.size() > 2000) return;
        if (value instanceof Map<?, ?> map) {
            for (var entry : map.entrySet())
                if (!DirectorySensitiveAttributes.sensitive(entry.getKey().toString()))
                    collect(
                            entry.getValue(),
                            path.isEmpty()
                                    ? entry.getKey().toString()
                                    : path + "." + entry.getKey(),
                            fields,
                            depth + 1);
        } else if (value instanceof Collection<?> collection) {
            fields.put(path, "array");
            for (Object item : collection) collect(item, path, fields, depth + 1);
        } else if (!path.isEmpty())
            fields.putIfAbsent(
                    path,
                    value instanceof Number
                            ? "number"
                            : value instanceof Boolean ? "boolean" : "string");
    }

    private record LdapMetadata(List<Map<String, Object>> fields, List<String> modes) {}

    private LdapMetadata ldapDefinitions(Map<String, Object> config, String password) {
        URI uri = URI.create(NativeDirectoryPullService.required(config, "url"));
        if (!Set.of("ldap", "ldaps").contains(uri.getScheme())
                || uri.getHost() == null
                || uri.getUserInfo() != null) throw DirectoryMappingService.invalid();
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, uri.toString());
        env.put(Context.REFERRAL, "throw");
        env.put("com.sun.jndi.ldap.connect.timeout", "10000");
        env.put("com.sun.jndi.ldap.read.timeout", "30000");
        InitialLdapContext context = null;
        StartTlsResponse tls = null;
        DirContext schema = null;
        try {
            if (uri.getScheme().equals("ldaps")) {
                env.put(Context.SECURITY_AUTHENTICATION, "simple");
                env.put(
                        Context.SECURITY_PRINCIPAL,
                        NativeDirectoryPullService.required(config, "bindDn"));
                env.put(Context.SECURITY_CREDENTIALS, password);
                context = new InitialLdapContext(env, null);
            } else {
                context = new InitialLdapContext(env, null);
                tls = (StartTlsResponse) context.extendedOperation(new StartTlsRequest());
                tls.negotiate();
                context.addToEnvironment(Context.SECURITY_AUTHENTICATION, "simple");
                context.addToEnvironment(
                        Context.SECURITY_PRINCIPAL,
                        NativeDirectoryPullService.required(config, "bindDn"));
                context.addToEnvironment(Context.SECURITY_CREDENTIALS, password);
                context.reconnect(null);
            }
            List<String> modes = new ArrayList<>();
            modes.add("FULL");
            try {
                var root =
                        context.getAttributes(
                                "",
                                new String[] {
                                    "highestCommittedUSN", "currentTime", "dsServiceName"
                                });
                if (root.get("highestCommittedUSN") != null && root.get("dsServiceName") != null)
                    modes.add("USN");
                if (root.get("currentTime") != null) modes.add("TIMESTAMP");
            } catch (javax.naming.NamingException unavailable) {
                /* 无法证明增量能力时只提供全量。 */
            }
            schema = context.getSchema(NativeDirectoryPullService.required(config, "userBaseDn"));
            var entries = schema.listBindings("AttributeDefinition");
            List<Map<String, Object>> result = new ArrayList<>();
            try {
                while (entries.hasMore()) {
                    var binding = entries.next();
                    var attributes =
                            schema.getAttributes("AttributeDefinition/" + binding.getName());
                    String name = binding.getName();
                    if (DirectorySensitiveAttributes.sensitive(name)) continue;
                    Object syntax =
                            attributes.get("SYNTAX") == null
                                    ? "unknown"
                                    : attributes.get("SYNTAX").get();
                    boolean single = attributes.get("SINGLE-VALUE") != null;
                    result.add(
                            Map.of(
                                    "sourcePath",
                                    name,
                                    "type",
                                    syntax.toString(),
                                    "multiValued",
                                    !single,
                                    "evidence",
                                    "LDAP_SCHEMA"));
                    if (result.size() > 10000) throw DirectoryMappingService.invalid();
                }
            } finally {
                entries.close();
            }
            return new LdapMetadata(result, modes);
        } catch (Exception exception) {
            throw DirectoryMappingService.invalid();
        } finally {
            if (schema != null)
                try {
                    schema.close();
                } catch (Exception ignored) {
                }
            if (tls != null)
                try {
                    tls.close();
                } catch (Exception ignored) {
                }
            if (context != null)
                try {
                    context.close();
                } catch (Exception ignored) {
                }
        }
    }
}
