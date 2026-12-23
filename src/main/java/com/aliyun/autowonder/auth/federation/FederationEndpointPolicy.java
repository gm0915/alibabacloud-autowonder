package com.aliyun.autowonder.auth.federation;

import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.util.List;

/** Reject private-network endpoint probes unless an operator explicitly trusted the exact host. */
@Component
public class FederationEndpointPolicy {
    private final FederationProperties properties;

    public FederationEndpointPolicy(FederationProperties properties) {
        this.properties = properties;
    }

    public void requireHttps(String url) {
        URI uri = FederationProtocolSettings.https(url);
        requirePublicOrAllowlisted(uri, properties.getAllowedEndpointHosts(),
                "private identity endpoint is not allowlisted");
    }

    public void requireDirectory(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url);
        } catch (IllegalArgumentException e) {
            throw FederationProtocolSettings.invalid("directory endpoint url is invalid");
        }
        if (!"ldaps".equalsIgnoreCase(uri.getScheme())) {
            throw FederationProtocolSettings.invalid("directory endpoint requires ldaps");
        }
        requirePublicOrAllowlisted(uri, properties.getDirectoryAllowedHosts(),
                "private directory endpoint is not allowlisted");
    }

    private static void requirePublicOrAllowlisted(URI uri, List<String> allowedHosts, String rejection) {
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw FederationProtocolSettings.invalid("identity endpoint host is missing");
        }
        if (contains(allowedHosts, host)) return;
        try {
            for (InetAddress address : InetAddress.getAllByName(host)) {
                if ("https".equalsIgnoreCase(uri.getScheme()) ? restrictedHttpAddress(address) : isLocal(address)) {
                    throw FederationProtocolSettings.invalid(rejection);
                }
            }
        } catch (java.net.UnknownHostException e) {
            throw FederationProtocolSettings.invalid("identity endpoint DNS resolution failed");
        }
    }

    boolean trustedHttpHost(String host) {
        return contains(properties.getAllowedEndpointHosts(), host);
    }

    // The JDK site-local check does not cover 0/8, shared address space (100.64/10) or 240/4.
    static boolean restrictedHttpAddress(InetAddress address) {
        byte[] bytes = address.getAddress();
        return isLocal(address) || (bytes.length == 4
                && (bytes[0] == 0
                        || (bytes[0] == 100 && (bytes[1] & 0xc0) == 0x40)
                        || (bytes[0] & 0xff) >= 240));
    }

    private static boolean isLocal(InetAddress address) {
        byte[] bytes = address.getAddress();
        return address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()
                || (bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc);
    }

    private static boolean contains(List<String> hosts, String host) {
        return host != null && hosts != null && hosts.stream().anyMatch(host::equalsIgnoreCase);
    }
}
