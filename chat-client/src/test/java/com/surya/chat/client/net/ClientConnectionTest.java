package com.surya.chat.client.net;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLHandshakeException;
import java.io.EOFException;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;

import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientConnectionTest {

    @Test
    void classifiesPlainServerOnTlsPort() {
        String msg1 = ClientConnection.classifySslError(new SSLException("Unrecognized SSL message, plaintext connection?"));
        assertTrue(msg1.contains("Server does not speak TLS"));

        SSLHandshakeException remoteTerminated = new SSLHandshakeException("Remote host terminated the handshake");
        remoteTerminated.initCause(new EOFException("SSL peer shut down incorrectly"));
        String msg2 = ClientConnection.classifySslError(remoteTerminated);
        assertTrue(msg2.contains("Server does not speak TLS"));
    }

    @Test
    void classifiesUntrustedAndExpiredCertificates() {
        SSLHandshakeException untrusted = new SSLHandshakeException("PKIX path building failed");
        untrusted.initCause(new CertPathBuilderException("unable to find valid certification path"));
        assertTrue(ClientConnection.classifySslError(untrusted).contains("Certificate not trusted"));

        SSLHandshakeException expired = new SSLHandshakeException("Certificate check failed");
        expired.initCause(new CertificateExpiredException("NotAfter: Mon Jan 01 00:00:00 UTC 2024"));
        assertTrue(ClientConnection.classifySslError(expired).contains("expired"));

        SSLHandshakeException notYet = new SSLHandshakeException("Certificate check failed");
        notYet.initCause(new CertificateNotYetValidException("NotBefore: Mon Jan 01 00:00:00 UTC 2099"));
        assertTrue(ClientConnection.classifySslError(notYet).contains("expired or is not yet valid"));
    }

    @Test
    void classifiesHostnameMismatch() {
        SSLHandshakeException mismatch = new SSLHandshakeException("No subject alternative DNS name matching example.com found.");
        assertTrue(ClientConnection.classifySslError(mismatch).contains("Certificate does not match the host"));
    }
}
