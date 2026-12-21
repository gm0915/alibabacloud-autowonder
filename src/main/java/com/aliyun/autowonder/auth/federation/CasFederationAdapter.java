package com.aliyun.autowonder.auth.federation;

import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;

import java.io.StringReader;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/** CAS 3 direct service-ticket validation; the exact service contains the one-time AW state. */
@Component
public class CasFederationAdapter implements FederationProtocolAdapter {
    private static final String CAS_NS = "http://www.yale.edu/tp/cas";
    private final FederationHttpTransport transport;
    private final FederationEndpointPolicy policy;
    private final FederationStateStore store;

    public CasFederationAdapter(
            FederationHttpTransport transport,
            FederationEndpointPolicy policy,
            FederationStateStore store) {
        this.transport = transport;
        this.policy = policy;
        this.store = store;
    }

    public FederationProtocol protocol() {
        return FederationProtocol.CAS;
    }

    public AuthorizationRedirect buildAuthorizationRedirect(
            FederationConnectionDO c, String callback, String state) {
        FederationProtocolSettings.validate(c, protocol());
        policy.requireHttps(c.getOidcAuthorizeUrl());
        policy.requireHttps(c.getOidcTokenUrl());
        String service = OAuth2FederationAdapter.append(callback, "state", state);
        return new AuthorizationRedirect(
                OAuth2FederationAdapter.append(c.getOidcAuthorizeUrl(), "service", service),
                Map.of("requestId", state));
    }

    public ExternalIdentity verifyCallback(
            FederationConnectionDO c,
            FederationCallbackContext context,
            Map<String, String> state) {
        String ticket = OAuth2FederationAdapter.nonempty(context.parameter("ticket"));
        if (!ticket.startsWith("ST-")
                || ticket.length() > 4096
                || !store.claimAssertion(c.getId(), ticket, 600))
            throw FederationProtocolSettings.rejected(
                    "CAS service ticket is invalid or already consumed");
        String service =
                OAuth2FederationAdapter.append(
                        context.callbackUrl(),
                        "state",
                        OAuth2FederationAdapter.nonempty(state.get("requestId")));
        try {
            policy.requireHttps(c.getOidcTokenUrl());
            String body =
                    transport.get(
                            OAuth2FederationAdapter.append(
                                    c.getOidcTokenUrl(), "service", service, "ticket", ticket),
                            Map.of("Accept", "application/xml"));
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Document doc =
                    factory.newDocumentBuilder().parse(new InputSource(new StringReader(body)));
            Element root = doc.getDocumentElement();
            if (!CAS_NS.equals(root.getNamespaceURI())
                    || !"serviceResponse".equals(root.getLocalName())
                    || root.getElementsByTagNameNS(CAS_NS, "authenticationFailure").getLength() != 0
                    || root.getElementsByTagNameNS(CAS_NS, "authenticationSuccess").getLength()
                            != 1)
                throw FederationProtocolSettings.rejected(
                        "CAS did not authenticate service ticket");
            Element success =
                    (Element) root.getElementsByTagNameNS(CAS_NS, "authenticationSuccess").item(0);
            String subject =
                    field(success, c.getSubjectClaim() == null ? "user" : c.getSubjectClaim());
            return new ExternalIdentity(
                    c.getId(),
                    c.getIssuer(),
                    OAuth2FederationAdapter.nonempty(subject),
                    field(success, c.getNameClaim()),
                    field(success, c.getEmailClaim()),
                    null,
                    field(success, c.getUsernameClaim()),
                    Map.of("sessionIndex", ticket, "authIssuedAt", Long.toString(System.currentTimeMillis())));
        } catch (com.aliyun.autowonder.common.error.BizException e) {
            throw e;
        } catch (Exception e) {
            throw FederationProtocolSettings.rejected("CAS ticket validation failed");
        }
    }

    private static String field(Element success, String name) {
        if (name == null || name.isBlank()) return null;
        var nodes = success.getElementsByTagNameNS(CAS_NS, name);
        return nodes.getLength() == 1 ? nodes.item(0).getTextContent().trim() : null;
    }
}
