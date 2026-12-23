package com.aliyun.autowonder.auth.federation;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import okhttp3.OkHttpClient;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.UUID;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/** Per-suite loopback certificate, without changing the JVM trust store or hostname verifier. */
final class FederationTestHttps {
    private final SSLContext context;
    private final X509TrustManager trustManager;

    FederationTestHttps(Path directory) throws Exception {
        Path file = directory.resolve("idp.p12");
        String password = UUID.randomUUID().toString();
        var keytool = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "idp", "-keyalg", "EC", "-storetype", "PKCS12",
                "-keystore", file.toString(), "-storepass", password, "-dname", "CN=idp.test",
                "-ext", "SAN=ip:127.0.0.1,dns:idp.test").inheritIO().start();
        if (keytool.waitFor() != 0) throw new IllegalStateException("test key generation failed");
        var keys = KeyStore.getInstance(file.toFile(), password.toCharArray());
        Files.delete(file);
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(keys, password.toCharArray());
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(keys);
        trustManager = (X509TrustManager) tm.getTrustManagers()[0];
        context = SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(), tm.getTrustManagers(), null);
    }

    HttpsServer server() throws Exception {
        HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.start();
        return server;
    }

    OkHttpClient.Builder client() {
        return new OkHttpClient.Builder()
                .proxySelector(ProxySelector.of(null))
                .sslSocketFactory(context.getSocketFactory(), trustManager);
    }

    JdkFederationHttpTransport transport() {
        FederationProperties properties = new FederationProperties();
        properties.setAllowedEndpointHosts(List.of("127.0.0.1"));
        return new JdkFederationHttpTransport(properties, client().build());
    }
}
