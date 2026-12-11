package com.surya.chat.client.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PrefsTest {

    @Test
    void tlsDefaultsToOffForLocalHostsAndOnForRemoteHosts() {
        Prefs prefs = new Prefs();
        String originalHost = prefs.getHost();
        boolean hadExplicitTls = false;
        boolean originalTls = prefs.isTlsEnabled();
        try {
            prefs.clearTlsPreference();
            prefs.setHost("localhost");
            assertFalse(prefs.isTlsEnabled());

            prefs.setHost("127.0.0.1");
            assertFalse(prefs.isTlsEnabled());

            prefs.setHost("chat.example.com");
            assertTrue(prefs.isTlsEnabled());

            // Explicit override is respected
            prefs.setTlsEnabled(false);
            assertFalse(prefs.isTlsEnabled());
            prefs.setHost("localhost");
            prefs.setTlsEnabled(true);
            assertTrue(prefs.isTlsEnabled());
        } finally {
            prefs.setHost(originalHost);
            prefs.clearTlsPreference();
            if (hadExplicitTls) {
                prefs.setTlsEnabled(originalTls);
            }
        }
    }
}
