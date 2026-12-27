package com.aliyun.autowonder.auth.federation;

import com.aliyun.autowonder.branding.PlatformBrandingService;
import com.aliyun.autowonder.common.result.Result;
import com.aliyun.autowonder.redis.RedisManager;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;

import javax.servlet.http.HttpServletRequest;

/** OIDC RP/back-channel logout, SAML signed POST SLO and authenticated CAS back-channel SLO. */
@RestController
@RequestMapping("/api/auth/sso")
public class FederationLogoutController {
    private final FederationRegistryService registry;
    private final FederationSessionLinkService links;
    private final FederationStateStore states;
    private final OidcFederationAdapter oidc;
    private final SamlLogoutProtocol saml;
    private final RedisManager redis;
    private final PlatformBrandingService branding;
    private final FederationEndpointPolicy endpoints;

    public FederationLogoutController(
            FederationRegistryService registry,
            FederationSessionLinkService links,
            FederationStateStore states,
            OidcFederationAdapter oidc,
            SamlLogoutProtocol saml,
            RedisManager redis,
            PlatformBrandingService branding,
            FederationEndpointPolicy endpoints) {
        this.registry = registry;
        this.links = links;
        this.states = states;
        this.oidc = oidc;
        this.saml = saml;
        this.redis = redis;
        this.branding = branding;
        this.endpoints = endpoints;
    }

    @PostMapping("/logout")
    public Result<Map<String, String>> logout(
            @RequestHeader("Authorization") String authorization) {
        if (!authorization.startsWith("Bearer "))
            throw FederationProtocolSettings.rejected("bearer session required");
        Map<String, String> session = links.requireSession(authorization.substring(7));
        // Local exit must not depend on the upstream credential or configuration still being
        // usable.
        if (session.containsKey("localSessionId")) links.revokeLocal(session);
        if (!session.containsKey("providerId")) return Result.ok(localExit("local_only"));
        try {
            Long provider = Long.valueOf(session.get("providerId"));
            registry.requireEnabledConnectionState(provider);
            FederationConnectionDO connection = registry.requireConnection(provider);
            if (!Integer.valueOf(1).equals(connection.getEnabled())) {
                return Result.ok(localExit("unavailable"));
            }
            String destination = remoteLogout(provider, connection, session);
            if (destination == null) return Result.ok(localExit("local_only"));
            return Result.ok(Map.of("redirectUrl", destination, "remoteLogoutStatus", "requested"));
        } catch (RuntimeException e) {
            return Result.ok(localExit("unavailable"));
        }
    }

    private String remoteLogout(
            Long provider, FederationConnectionDO connection, Map<String, String> session) {
        FederationProtocol type = FederationProtocol.parse(connection.getProtocol());
        if (type == FederationProtocol.OIDC) {
            String endpoint = FederationProtocolSettings.get(connection, "oidcEndSessionUrl", null);
            if (endpoint == null) return null;
            endpoints.requireHttps(endpoint);
            String hint = OAuth2FederationAdapter.nonempty(links.idTokenHint(session));
            String token = random();
            states.saveLoginState(token, logoutState(provider, token), 600);
            return OAuth2FederationAdapter.append(
                    endpoint,
                    "id_token_hint",
                    hint,
                    "client_id",
                    connection.getClientId(),
                    "post_logout_redirect_uri",
                    callback(provider),
                    "state",
                    token);
        }
        if (type == FederationProtocol.SAML2) {
            String endpoint = FederationProtocolSettings.get(connection, "samlSloUrl", null);
            if (endpoint == null) return null;
            endpoints.requireHttps(endpoint);
            String token = random();
            FederationLoginState state = logoutState(provider, "_" + random());
            if ("HTTP-Redirect"
                    .equals(
                            FederationProtocolSettings.get(
                                    connection, "samlSloBinding", "HTTP-POST"))) {
                String destination =
                        saml.redirectRequest(
                                connection, session, state.getRequestId(), endpoint, token);
                states.saveLoginState(token, state, 600);
                return destination;
            }
            String payload = saml.request(connection, session, state.getRequestId(), endpoint);
            states.saveLoginState(token, state, 600);
            return saveForm(endpoint, "SAMLRequest", payload, token);
        }
        return null;
    }

    private static Map<String, String> localExit(String status) {
        if (!"unavailable".equals(status))
            return Map.of("redirectUrl", "/login", "remoteLogoutStatus", status);
        return Map.of(
                "redirectUrl",
                "/login",
                "remoteLogoutStatus",
                status,
                "remoteLogoutMessage",
                com.aliyun.autowonder.common.i18n.SystemMessages.render(
                        "federation.remote_logout_unavailable",
                        null,
                        "Local sign-out completed, but the identity provider sign-out could not be"
                                + " completed"));
    }

    @GetMapping("/{providerId}/logout/callback")
    public ResponseEntity<Void> oidcCallback(
            @PathVariable Long providerId, @RequestParam String state) {
        requireLogoutState(providerId, state);
        return ResponseEntity.status(HttpStatus.SEE_OTHER)
                .location(URI.create("/login?local=1"))
                .build();
    }

    @PostMapping("/{providerId}/logout/oidc")
    public ResponseEntity<Void> backChannel(
            @PathVariable Long providerId, @RequestParam("logout_token") String token) {
        FederationConnectionDO c = registry.requireConnection(providerId);
        if (FederationProtocol.parse(c.getProtocol()) != FederationProtocol.OIDC)
            throw FederationProtocolSettings.rejected("connection does not support OIDC logout");
        var claims = oidc.verifyLogoutToken(c, token);
        if (!states.claimAssertion(providerId, "logout:" + claims.getId(), 600))
            return ResponseEntity.ok().build();
        String sid = claims.get("sid", String.class);
        if (sid != null) links.revoke(providerId, "sid", sid);
        else links.revoke(providerId, "sub", claims.getSubject(), claims.getIssuedAt().getTime());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).build();
    }

    @PostMapping("/{providerId}/logout/saml")
    public ResponseEntity<String> samlLogout(
            @PathVariable Long providerId, @RequestParam Map<String, String> parameters) {
        FederationConnectionDO c = registry.requireConnection(providerId);
        if (FederationProtocol.parse(c.getProtocol()) != FederationProtocol.SAML2)
            throw FederationProtocolSettings.rejected("connection does not support SAML logout");
        String response = parameters.get("SAMLResponse");
        String request = parameters.get("SAMLRequest");
        if ((response == null) == (request == null))
            throw FederationProtocolSettings.rejected(
                    "exactly one SAML logout message is required");
        var message =
                saml.verify(c, response == null ? request : response, samlCallback(providerId));
        return handleSamlLogout(providerId, c, message, parameters.get("RelayState"));
    }

    @GetMapping("/{providerId}/logout/saml")
    public ResponseEntity<String> samlRedirectLogout(
            @PathVariable Long providerId, HttpServletRequest request) {
        FederationConnectionDO connection = registry.requireConnection(providerId);
        if (FederationProtocol.parse(connection.getProtocol()) != FederationProtocol.SAML2) {
            throw FederationProtocolSettings.rejected("connection does not support SAML logout");
        }
        var message =
                saml.verifyRedirect(connection, request.getQueryString(), samlCallback(providerId));
        return handleSamlLogout(
                providerId,
                connection,
                message,
                SamlRedirectBinding.relayState(request.getQueryString()));
    }

    private ResponseEntity<String> handleSamlLogout(
            Long providerId,
            FederationConnectionDO c,
            SamlLogoutProtocol.Message message,
            String relay) {
        if (message.response()) {
            FederationLoginState state = requireLogoutState(providerId, relay);
            if (!state.getRequestId().equals(message.inResponseTo()))
                throw FederationProtocolSettings.rejected(
                        "SAML logout response correlation mismatch");
            return ResponseEntity.status(HttpStatus.SEE_OTHER)
                    .location(URI.create("/login?local=1"))
                    .body("");
        }
        if (message.nameId() == null || message.nameId().isBlank())
            throw FederationProtocolSettings.rejected("SAML logout NameID is missing");
        if (message.sessionIndices().isEmpty())
            links.revoke(providerId, "sub", message.nameId(), message.issuedAt());
        else for (String index : message.sessionIndices()) links.revoke(providerId, "sid", index);
        String destination =
                FederationProtocolSettings.get(
                        c,
                        "samlSloResponseUrl",
                        FederationProtocolSettings.get(c, "samlSloUrl", null));
        endpoints.requireHttps(destination);
        if ("HTTP-Redirect"
                .equals(FederationProtocolSettings.get(c, "samlSloBinding", "HTTP-POST"))) {
            String location =
                    saml.redirectResponse(c, message.id(), "_" + random(), destination, relay);
            return ResponseEntity.status(HttpStatus.SEE_OTHER)
                    .cacheControl(CacheControl.noStore())
                    .location(URI.create(location))
                    .body("");
        }
        String payload = saml.response(c, message.id(), "_" + random(), destination);
        return form(destination, "SAMLResponse", payload, relay);
    }

    @PostMapping("/{providerId}/logout/cas")
    public ResponseEntity<Void> casLogout(
            @PathVariable Long providerId,
            @RequestParam("logoutRequest") String xml,
            HttpServletRequest request) {
        FederationConnectionDO c = registry.requireConnection(providerId);
        if (FederationProtocol.parse(c.getProtocol()) != FederationProtocol.CAS)
            throw FederationProtocolSettings.rejected("connection does not support CAS logout");
        String trusted = FederationProtocolSettings.get(c, "casSloAllowedAddresses", "");
        if (!request.isSecure()
                || Arrays.stream(trusted.split(","))
                        .map(String::trim)
                        .noneMatch(request.getRemoteAddr()::equals))
            throw FederationProtocolSettings.rejected("CAS logout sender is not authenticated");
        var document = SamlLogoutProtocol.parse(xml.getBytes(StandardCharsets.UTF_8));
        var root = document.getDocumentElement();
        if (!SamlLogoutProtocol.P.equals(root.getNamespaceURI())
                || !"LogoutRequest".equals(root.getLocalName()))
            throw FederationProtocolSettings.rejected("invalid CAS logout request");
        String index = SamlLogoutProtocol.direct(root, SamlLogoutProtocol.P, "SessionIndex");
        if (index == null || index.isBlank())
            throw FederationProtocolSettings.rejected("CAS logout session index is missing");
        if (states.claimAssertion(providerId, "cas-logout:" + root.getAttribute("ID"), 600))
            links.revoke(providerId, "sid", index);
        return ResponseEntity.ok().build();
    }

    @GetMapping("/logout/form")
    public ResponseEntity<String> logoutForm(@RequestParam String ticket) {
        @SuppressWarnings("unchecked")
        Map<String, String> data = redis.getAndDelete("federation:logout-form:" + ticket);
        if (data == null) throw FederationProtocolSettings.rejected("logout form expired");
        FederationBrowserBinding.require(data.get("browser"));
        return form(
                data.get("destination"), data.get("field"), data.get("payload"), data.get("relay"));
    }

    private String saveForm(String destination, String field, String payload, String relay) {
        String ticket = random();
        Map<String, String> data = new LinkedHashMap<>();
        data.put("destination", destination);
        data.put("field", field);
        data.put("payload", payload);
        data.put("relay", relay);
        data.put(
                "browser",
                FederationBrowserBinding.capture(
                        branding.effectivePublicBaseUrl().startsWith("https://")));
        redis.set("federation:logout-form:" + ticket, (java.io.Serializable) data, 120);
        return "/api/auth/sso/logout/form?ticket=" + ticket;
    }

    private FederationLoginState logoutState(Long provider, String requestId) {
        FederationLoginState state = new FederationLoginState();
        state.setPurpose(FederationLoginState.Purpose.LOGOUT);
        state.setProviderId(provider);
        state.setRequestId(requestId);
        state.setBrowserBinding(
                FederationBrowserBinding.capture(
                        branding.effectivePublicBaseUrl().startsWith("https://")));
        return state;
    }

    private FederationLoginState requireLogoutState(Long provider, String token) {
        FederationLoginState state = states.consumeLoginState(token);
        if (state == null
                || state.getPurpose() != FederationLoginState.Purpose.LOGOUT
                || !provider.equals(state.getProviderId()))
            throw FederationProtocolSettings.rejected("logout state is invalid");
        FederationBrowserBinding.require(state.getBrowserBinding());
        return state;
    }

    private String callback(Long provider) {
        return branding.effectivePublicBaseUrl() + "/api/auth/sso/" + provider + "/logout/callback";
    }

    private String samlCallback(Long provider) {
        return branding.effectivePublicBaseUrl() + "/api/auth/sso/" + provider + "/logout/saml";
    }

    private static String random() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static ResponseEntity<String> form(
            String destination, String field, String payload, String relay) {
        String nonce = random();
        String page =
                "<!doctype html><meta charset=\"utf-8\"><form method=\"post\" action=\""
                        + escape(destination)
                        + "\">"
                        + "<input type=\"hidden\" name=\""
                        + field
                        + "\" value=\""
                        + escape(payload)
                        + "\">"
                        + (relay == null
                                ? ""
                                : "<input type=\"hidden\" name=\"RelayState\" value=\""
                                        + escape(relay)
                                        + "\">")
                        + "</form><script nonce=\""
                        + nonce
                        + "\">document.forms[0].submit()</script>";
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .cacheControl(CacheControl.noStore())
                .header(
                        "Content-Security-Policy",
                        "default-src 'none'; script-src 'nonce-"
                                + nonce
                                + "'; form-action https:; base-uri 'none'; frame-ancestors 'none'")
                .body(page);
    }

    private static ResponseEntity<String> html(String body) {
        return ResponseEntity.ok()
                .contentType(MediaType.TEXT_HTML)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    private static String escape(String value) {
        return value.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }
}
