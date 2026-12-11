package com.surya.chat.client.net;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/**
 * Builds an {@link SSLContext} combining the JDK default trust store with an optional
 * user-selected X.509 certificate (.crt/.pem). Never disables certificate or hostname checks.
 */
public final class SslContextFactory {

    private SslContextFactory() {
    }

    public static SSLContext create(String trustedCertPath) throws IOException {
        try {
            X509TrustManager defaultTm = createTrustManager(null);
            if (trustedCertPath == null || trustedCertPath.isBlank()) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[]{defaultTm}, null);
                return ctx;
            }

            Path certFile = Path.of(trustedCertPath.trim());
            if (!Files.isRegularFile(certFile)) {
                throw new IOException("Trusted certificate file not found: " + certFile);
            }

            KeyStore customKs = KeyStore.getInstance(KeyStore.getDefaultType());
            customKs.load(null, null);
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            try (InputStream in = Files.newInputStream(certFile)) {
                Collection<? extends Certificate> certs = cf.generateCertificates(in);
                if (certs.isEmpty()) {
                    throw new IOException("No X.509 certificates found in " + certFile);
                }
                int idx = 0;
                for (Certificate cert : certs) {
                    customKs.setCertificateEntry("trusted-" + idx++, cert);
                }
            }

            X509TrustManager customTm = createTrustManager(customKs);
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[]{new CompositeTrustManager(defaultTm, customTm)}, null);
            return ctx;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to load trusted certificate: " + e.getMessage(), e);
        }
    }

    private static X509TrustManager createTrustManager(KeyStore ks) throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager x509) {
                return x509;
            }
        }
        throw new IllegalStateException("No X509TrustManager available");
    }

    private static final class CompositeTrustManager implements X509TrustManager {
        private final X509TrustManager primary;
        private final X509TrustManager secondary;

        CompositeTrustManager(X509TrustManager primary, X509TrustManager secondary) {
            this.primary = primary;
            this.secondary = secondary;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkClientTrusted(chain, authType);
            } catch (CertificateException ex) {
                secondary.checkClientTrusted(chain, authType);
            }
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                primary.checkServerTrusted(chain, authType);
            } catch (CertificateException primaryEx) {
                secondary.checkServerTrusted(chain, authType);
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> issuers = new ArrayList<>();
            issuers.addAll(Arrays.asList(primary.getAcceptedIssuers()));
            issuers.addAll(Arrays.asList(secondary.getAcceptedIssuers()));
            return issuers.toArray(new X509Certificate[0]);
        }
    }
}
