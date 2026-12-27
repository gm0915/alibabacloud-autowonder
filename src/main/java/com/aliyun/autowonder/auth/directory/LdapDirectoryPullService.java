package com.aliyun.autowonder.auth.directory;

import static com.aliyun.autowonder.auth.directory.NativeDirectoryPullService.*;

import com.aliyun.autowonder.json.JSON;

import org.springframework.stereotype.Service;

import java.net.URI;
import java.nio.*;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.naming.*;
import javax.naming.directory.*;
import javax.naming.ldap.*;

/** JNDI TLS目录只读；分页未读完、AD分段成员不全或任何LDAP异常均拒绝发布。 */
@Service
public class LdapDirectoryPullService {
    private static final ThreadLocal<Boolean> RESUMED = new ThreadLocal<>();
    @org.springframework.beans.factory.annotation.Autowired private DirectoryCursorDao cursors;
    @org.springframework.beans.factory.annotation.Autowired private DirectoryObjectDao objects;

    @org.springframework.beans.factory.annotation.Autowired
    private DirectoryConfigurationService configurations;

    @org.springframework.beans.factory.annotation.Autowired private DirectoryPageStore pages;

    public DirectoryPullResult pull(
            DirectorySourceDO source, Map<String, Object> config, String password) {
        String url = required(config, "url");
        URI uri = URI.create(url);
        if (!Set.of("ldaps", "ldap").contains(uri.getScheme())
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getQuery() != null
                || uri.getFragment() != null
                || !(uri.getPath() == null || uri.getPath().isEmpty() || uri.getPath().equals("/")))
            throw DirectoryMappingService.invalid();
        Hashtable<String, Object> env = new Hashtable<>();
        env.put(Context.INITIAL_CONTEXT_FACTORY, "com.sun.jndi.ldap.LdapCtxFactory");
        env.put(Context.PROVIDER_URL, url);
        env.put(Context.REFERRAL, "throw");
        env.put("com.sun.jndi.ldap.connect.timeout", "10000");
        env.put("com.sun.jndi.ldap.read.timeout", "30000");
        env.put("java.naming.ldap.attributes.binary", "objectGUID invocationId");
        InitialLdapContext context = null;
        StartTlsResponse tls = null;
        try {
            if (uri.getScheme().equals("ldaps")) {
                env.put(Context.SECURITY_AUTHENTICATION, "simple");
                env.put(Context.SECURITY_PRINCIPAL, required(config, "bindDn"));
                env.put(Context.SECURITY_CREDENTIALS, password);
                context = new InitialLdapContext(env, null);
            } else {
                context = new InitialLdapContext(env, null);
                tls = (StartTlsResponse) context.extendedOperation(new StartTlsRequest());
                tls.negotiate();
                context.addToEnvironment(Context.SECURITY_AUTHENTICATION, "simple");
                context.addToEnvironment(Context.SECURITY_PRINCIPAL, required(config, "bindDn"));
                context.addToEnvironment(Context.SECURITY_CREDENTIALS, password);
                context.reconnect(null);
            }
            boolean ad = "AD".equals(source.getSourceType());
            String stable =
                    text(config.getOrDefault("stableIdAttribute", ad ? "objectGUID" : "entryUUID"));
            if (!Set.of("entryUUID", "objectGUID").contains(stable))
                throw DirectoryMappingService.invalid();
            Window window;
            try {
                window = window(context, source, config, ad);
            } catch (NamingException unsupported) {
                window = new Window(false, ad ? "USN" : "TIMESTAMP", null, null, url);
            }
            String userBase = required(config, "userBaseDn");
            String userFilter =
                    text(
                            config.getOrDefault(
                                    "userFilter",
                                    ad
                                            ? "(&(objectCategory=person)(objectClass=user))"
                                            : "(objectClass=inetOrgPerson)"));
            List<Map<String, Object>> users = search(context, userBase, window.filter(userFilter));
            List<Map<String, Object>> groups =
                    config.get("groupBaseDn") == null
                            ? List.of()
                            : search(
                                    context,
                                    required(config, "groupBaseDn"),
                                    window.filter(
                                            text(
                                                    config.getOrDefault(
                                                            "groupFilter",
                                                            ad
                                                                    ? "(objectClass=group)"
                                                                    : "(objectClass=groupOfNames)"))));
            List<Map<String, Object>> orgs =
                    config.get("organizationBaseDn") == null
                            ? List.of()
                            : search(
                                    context,
                                    required(config, "organizationBaseDn"),
                                    window.filter(
                                            text(
                                                    config.getOrDefault(
                                                            "organizationFilter",
                                                            "(objectClass=organizationalUnit)"))));
            Set<String> changedUsers = new HashSet<>();
            for (var row : users) changedUsers.add(required(row, stable));
            var previous =
                    objects == null
                            ? List.<DirectoryObjectDO>of()
                            : objects.listBySource(source.getId());
            if (window.incremental()) {
                users = merge(previous, "USER", users, stable);
                groups = merge(previous, "GROUP", groups, stable);
                orgs = merge(previous, "ORG", orgs, stable);
            }
            DirectoryPullResult out = new DirectoryPullResult();
            Map<String, String> orgByDn = new HashMap<>(), userByDn = new HashMap<>();
            for (var old : previous) {
                var attributes = map(JSON.parseObject(old.getAttributesJson()));
                if (attributes.get("dn") == null) continue;
                if ("USER".equals(old.getObjectType()))
                    userByDn.put(canonical(text(attributes.get("dn"))), old.getExternalId());
                if ("ORG".equals(old.getObjectType()))
                    orgByDn.put(canonical(text(attributes.get("dn"))), old.getExternalId());
            }
            for (var org : orgs) orgByDn.put(canonical(required(org, "dn")), required(org, stable));
            for (var row : users) {
                String id = required(row, stable);
                userByDn.put(canonical(required(row, "dn")), id);
                DirectoryObjectDO object = new DirectoryObjectDO();
                object.setObjectType("USER");
                object.setExternalId(id);
                object.setDisplayName(text(row.get("displayName")));
                object.setActive(
                        ad
                                        && row.get("userAccountControl") != null
                                        && (Long.parseLong(text(row.get("userAccountControl"))) & 2)
                                                != 0
                                ? 0
                                : (!ad && row.get("pwdAccountLockedTime") != null ? 0 : 1));
                object.setAttributesJson(JSON.toJSONString(row));
                out.objects().add(object);
                out.users().put(id, row);
                String parent = nearestOrg(required(row, "dn"), orgByDn);
                if (parent != null) out.relations().add(relation("USER", id, parent, 1));
            }
            for (var org : orgs) {
                String id = required(org, stable);
                DirectoryObjectDO object = new DirectoryObjectDO();
                object.setObjectType("ORG");
                object.setExternalId(id);
                object.setDisplayName(text(org.getOrDefault("ou", org.get("name"))));
                object.setParentExternalId(nearestOrg(required(org, "dn"), orgByDn));
                object.setActive(1);
                object.setAttributesJson(JSON.toJSONString(org));
                out.objects().add(object);
            }
            String memberAttribute = text(config.getOrDefault("groupMemberAttribute", "member"));
            for (var group : groups) {
                String id = required(group, stable);
                DirectoryObjectDO object = new DirectoryObjectDO();
                object.setObjectType("GROUP");
                object.setExternalId(id);
                object.setDisplayName(text(group.get("cn")));
                object.setActive(1);
                object.setAttributesJson(JSON.toJSONString(group));
                out.objects().add(object);
                Object members = group.get(memberAttribute);
                Collection<?> list =
                        members instanceof Collection<?> c
                                ? c
                                : members == null ? List.of() : List.of(members);
                for (Object dn : list) {
                    String userId = userByDn.get(canonical(dn.toString()));
                    if (userId != null) out.relations().add(relation("USER", userId, id, 0));
                    else {
                        var unresolved =
                                (List<String>)
                                        group.computeIfAbsent(
                                                "_unresolvedMembers",
                                                ignored -> new ArrayList<String>());
                        unresolved.add(dn.toString());
                    }
                }
                object.setAttributesJson(JSON.toJSONString(group));
            }
            for (var row : out.users().values())
                if (row.get("manager") != null) {
                    String id = userByDn.get(canonical(text(row.get("manager"))));
                    if (id == null) row.put("_unresolvedManagerDn", text(row.get("manager")));
                    else row.put("managerId", id);
                }
            Set<String> explicit = new HashSet<>();
            if (window.incremental())
                for (var object : out.objects())
                    if ("USER".equals(object.getObjectType())
                            && Integer.valueOf(0).equals(object.getActive())
                            && changedUsers.contains(object.getExternalId()))
                        explicit.add(object.getExternalId());
            for (var object : out.objects())
                if ("USER".equals(object.getObjectType()))
                    object.setAttributesJson(
                            JSON.toJSONString(out.users().get(object.getExternalId())));
            return new DirectoryPullResult(
                    out.objects(),
                    out.relations(),
                    out.users(),
                    window.cursorJson(),
                    window.incremental() ? "INCREMENTAL" : "FULL",
                    explicit);
        } catch (Exception exception) {
            if (exception instanceof NamingException
                    && Boolean.TRUE.equals(RESUMED.get())
                    && pages != null) {
                pages.discardCurrent();
                RESUMED.remove();
                return pull(source, config, password);
            }
            throw DirectoryMappingService.invalid();
        } finally {
            RESUMED.remove();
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

    private record Window(
            boolean incremental, String kind, String watermark, String previous, String server) {
        String filter(String original) {
            if (!incremental) return original;
            String attribute = "USN".equals(kind) ? "uSNChanged" : "modifyTimestamp";
            return "(&" + original + "(" + attribute + ">=" + previous + ")(" + attribute + "<="
                    + watermark + "))";
        }

        String cursorJson() {
            return watermark == null
                    ? null
                    : JSON.toJSONString(
                            Map.of("kind", kind, "watermark", watermark, "server", server));
        }
    }

    private Window window(
            InitialLdapContext context,
            DirectorySourceDO source,
            Map<String, Object> config,
            boolean ad)
            throws Exception {
        String requested = text(config.getOrDefault("incrementalMode", "FULL"));
        if (!Set.of("FULL", "AUTO", "USN", "TIMESTAMP").contains(requested))
            throw DirectoryMappingService.invalid();
        var root =
                context.getAttributes(
                        "", new String[] {"currentTime", "highestCommittedUSN", "dsServiceName"});
        String kind =
                !"TIMESTAMP".equals(requested) && ad && root.get("highestCommittedUSN") != null
                        ? "USN"
                        : "TIMESTAMP";
        String high = attribute(root, kind.equals("USN") ? "highestCommittedUSN" : "currentTime");
        String server = required(config, "url");
        if (ad && root.get("dsServiceName") != null) {
            String service = root.get("dsServiceName").get().toString();
            var attributes = context.getAttributes(service, new String[] {"invocationId"});
            if (attributes.get("invocationId") != null) {
                Object invocation = attributes.get("invocationId").get();
                server +=
                        ":"
                                + (invocation instanceof byte[] bytes
                                        ? Base64.getEncoder().encodeToString(bytes)
                                        : invocation.toString());
            } else return new Window(false, kind, null, null, server);
        }
        if (high == null
                || kind.equals("USN") && !high.matches("[0-9]+")
                || kind.equals("TIMESTAMP") && !high.matches("[0-9]{14}(?:\\.[0-9]+)?Z"))
            return new Window(false, kind, null, null, server);
        var state = cursors == null ? null : cursors.find(source.getId());
        String prior = null;
        boolean incremental = false;
        if (state != null
                && configurations != null
                && ((Number) state.get("config_version")).longValue()
                        == configurations.required(source.getId()).getVersion()) {
            var saved = map(JSON.parseObject(state.get("cursor_json").toString()));
            prior = text(saved.get("watermark"));
            if (prior != null
                    && !(kind.equals("USN")
                            ? prior.matches("[0-9]+")
                            : prior.matches("[0-9]{14}(?:\\.[0-9]+)?Z"))) prior = null;
            Object full = state.get("last_full_at");
            long maxHours =
                    config.get("fullReconcileHours") instanceof Number n ? n.longValue() : 24;
            if (maxHours < 1 || maxHours > 720) throw DirectoryMappingService.invalid();
            incremental =
                    !"FULL".equals(requested)
                            && ("AUTO".equals(requested) || kind.equals(requested))
                            && server.equals(saved.get("server"))
                            && kind.equals(saved.get("kind"))
                            && prior != null
                            && full instanceof java.util.Date date
                            && System.currentTimeMillis() - date.getTime() < maxHours * 3600000L;
            if (incremental)
                incremental =
                        kind.equals("USN")
                                ? new java.math.BigInteger(high)
                                                .compareTo(new java.math.BigInteger(prior))
                                        >= 0
                                : high.compareTo(prior) >= 0;
        }
        return new Window(incremental, kind, high, prior, server);
    }

    private String attribute(Attributes attributes, String name) throws NamingException {
        return attributes.get(name) == null ? null : attributes.get(name).get().toString();
    }

    private List<Map<String, Object>> merge(
            List<DirectoryObjectDO> previous,
            String type,
            List<Map<String, Object>> updates,
            String stable) {
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (var old : previous)
            if (type.equals(old.getObjectType()) && !Integer.valueOf(0).equals(old.getActive()))
                merged.put(old.getExternalId(), map(JSON.parseObject(old.getAttributesJson())));
        for (var update : updates) merged.put(required(update, stable), update);
        return new ArrayList<>(merged.values());
    }

    private List<Map<String, Object>> search(InitialLdapContext context, String base, String filter)
            throws Exception {
        if (filter.length() > 4096 || !filter.startsWith("("))
            throw DirectoryMappingService.invalid();
        List<Map<String, Object>> rows = new ArrayList<>();
        byte[] cookie = null;
        Set<String> cookies = new HashSet<>();
        SearchControls controls = new SearchControls();
        controls.setSearchScope(SearchControls.SUBTREE_SCOPE);
        controls.setTimeLimit(30000);
        controls.setReturningObjFlag(false);
        controls.setReturningAttributes(
                new String[] {
                    "*",
                    "entryUUID",
                    "modifyTimestamp",
                    "entryCSN",
                    "pwdAccountLockedTime",
                    "objectGUID",
                    "uSNChanged"
                });
        do {
            String pageKey =
                    "LDAP:"
                            + base
                            + ":"
                            + filter
                            + ":"
                            + (cookie == null ? "" : Base64.getEncoder().encodeToString(cookie));
            String cached = pages == null ? null : pages.cached(pageKey);
            if (cached != null) {
                RESUMED.set(true);
                var page = map(JSON.parseObject(cached));
                rows.addAll(items(page.get("rows")));
                String next = required(page, "next");
                cookie = next.equals("END") ? null : Base64.getDecoder().decode(next);
                if (cookie != null && !cookies.add(next)) throw DirectoryMappingService.invalid();
                continue;
            }
            int pageStart = rows.size();
            context.setRequestControls(
                    new Control[] {new PagedResultsControl(500, cookie, Control.CRITICAL)});
            NamingEnumeration<SearchResult> results = context.search(base, filter, controls);
            try {
                while (results.hasMore()) {
                    SearchResult result = results.next();
                    Map<String, Object> row = readRow(context, result);
                    rows.add(row);
                    if (rows.size() > 200000) throw DirectoryMappingService.invalid();
                }
            } finally {
                results.close();
            }
            PagedResultsResponseControl page = null;
            Control[] response = context.getResponseControls();
            if (response != null)
                for (Control control : response)
                    if (control instanceof PagedResultsResponseControl p) page = p;
            if (page == null) throw DirectoryMappingService.invalid();
            cookie = page.getCookie();
            if (pages != null)
                pages.save(
                        pageKey,
                        JSON.toJSONString(
                                Map.of(
                                        "rows",
                                        new ArrayList<>(rows.subList(pageStart, rows.size())),
                                        "next",
                                        cookie == null || cookie.length == 0
                                                ? "END"
                                                : Base64.getEncoder().encodeToString(cookie))));
            if (cookie != null
                    && cookie.length > 0
                    && !cookies.add(Base64.getEncoder().encodeToString(cookie)))
                throw DirectoryMappingService.invalid();
        } while (cookie != null && cookie.length > 0);
        return rows;
    }

    Map<String, Object> readRow(InitialLdapContext context, SearchResult result) throws Exception {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("dn", result.getNameInNamespace());
        NamingEnumeration<? extends Attribute> attrs = result.getAttributes().getAll();
        try {
            while (attrs.hasMore()) {
                Attribute attribute = attrs.next();
                String name = attribute.getID();
                name =
                        switch (name.toLowerCase(Locale.ROOT)) {
                            case "entryuuid" -> "entryUUID";
                            case "objectguid" -> "objectGUID";
                            case "displayname" -> "displayName";
                            case "useraccountcontrol" -> "userAccountControl";
                            case "pwdaccountlockedtime" -> "pwdAccountLockedTime";
                            case "telephonenumber" -> "telephoneNumber";
                            default -> name;
                        };
                if (DirectorySensitiveAttributes.sensitive(name)) continue;
                List<Object> values = new ArrayList<>();
                var all = attribute.getAll();
                try {
                    while (all.hasMore()) {
                        Object value = all.next();
                        values.add(
                                value instanceof byte[] bytes
                                        ? (name.equalsIgnoreCase("objectGUID")
                                                ? guid(bytes)
                                                : Base64.getEncoder().encodeToString(bytes))
                                        : value);
                    }
                } finally {
                    all.close();
                }
                if (name.toLowerCase(Locale.ROOT).contains(";range=")) {
                    // AD自动分段必须显式拉至最后一段；中间失败直接终止本次全量。
                    String root = name.substring(0, name.indexOf(';'));
                    values = range(context, result.getNameInNamespace(), root, name, values);
                    name = root;
                }
                row.put(name, values.size() == 1 ? values.getFirst() : values);
            }
        } finally {
            attrs.close();
        }
        return row;
    }

    private List<Object> range(
            InitialLdapContext context, String dn, String root, String first, List<Object> values)
            throws Exception {
        String name = first;
        int pages = 0;
        while (!name.endsWith("-*")) {
            if (++pages > 10000) throw DirectoryMappingService.invalid();
            int dash = name.lastIndexOf('-');
            int next = Integer.parseInt(name.substring(dash + 1)) + 1;
            Attributes attrs =
                    context.getAttributes(dn, new String[] {root + ";range=" + next + "-*"});
            var all = attrs.getAll();
            Attribute found = null;
            try {
                while (all.hasMore()) {
                    var candidate = all.next();
                    if (candidate
                            .getID()
                            .toLowerCase(Locale.ROOT)
                            .startsWith(root.toLowerCase(Locale.ROOT) + ";range=" + next + "-"))
                        found = candidate;
                }
            } finally {
                all.close();
            }
            if (found == null) throw DirectoryMappingService.invalid();
            name = found.getID();
            var members = found.getAll();
            try {
                while (members.hasMore()) values.add(members.next());
            } finally {
                members.close();
            }
        }
        return values;
    }

    static String guid(byte[] bytes) {
        if (bytes.length != 16) throw DirectoryMappingService.invalid();
        ByteBuffer first = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        long a = Integer.toUnsignedLong(first.getInt());
        int b = Short.toUnsignedInt(first.getShort()), c = Short.toUnsignedInt(first.getShort());
        return String.format(
                Locale.ROOT,
                "%08x-%04x-%04x-%02x%02x-%02x%02x%02x%02x%02x%02x",
                a,
                b,
                c,
                bytes[8] & 255,
                bytes[9] & 255,
                bytes[10] & 255,
                bytes[11] & 255,
                bytes[12] & 255,
                bytes[13] & 255,
                bytes[14] & 255,
                bytes[15] & 255);
    }

    private String nearestOrg(String dn, Map<String, String> orgByDn) throws InvalidNameException {
        LdapName name = new LdapName(dn);
        for (int length = name.size() - 1; length > 0; length--) {
            String id = orgByDn.get(canonical(name.getPrefix(length).toString()));
            if (id != null) return id;
        }
        return null;
    }

    private String canonical(String dn) throws InvalidNameException {
        return new LdapName(new LdapName(dn).getRdns()).toString().toLowerCase(Locale.ROOT);
    }

    static DirectoryRelationDO relation(
            String ownerType, String owner, String target, int primary) {
        var relation = new DirectoryRelationDO();
        relation.setOwnerType(ownerType);
        relation.setOwnerExternalId(owner);
        relation.setRelationType("MEMBER_OF");
        relation.setTargetExternalId(target);
        relation.setIsPrimary(primary);
        return relation;
    }
}
