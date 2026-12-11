package com.surya.chat.network;

import com.surya.chat.util.Config;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks active and unauthenticated TCP connections per remote address.
 */
public final class ConnectionLimiter {

    private final int maxPerAddress;
    private final int maxUnauthenticatedPerAddress;
    private final ConcurrentHashMap<String, Counts> countsByAddress = new ConcurrentHashMap<>();

    public ConnectionLimiter(Config config) {
        this.maxPerAddress = config.getMaxConnectionsPerAddress();
        this.maxUnauthenticatedPerAddress = config.getMaxUnauthenticatedPerAddress();
    }

    public boolean tryAcquire(String remoteAddress) {
        Counts counts = countsByAddress.computeIfAbsent(remoteAddress, k -> new Counts());
        synchronized (counts) {
            if (counts.total >= maxPerAddress || counts.unauthenticated >= maxUnauthenticatedPerAddress) {
                return false;
            }
            counts.total++;
            counts.unauthenticated++;
            return true;
        }
    }

    public void markAuthenticated(String remoteAddress) {
        Counts counts = countsByAddress.get(remoteAddress);
        if (counts == null) {
            return;
        }
        synchronized (counts) {
            if (counts.unauthenticated > 0) {
                counts.unauthenticated--;
            }
        }
    }

    public void release(String remoteAddress, boolean wasAuthenticated) {
        Counts counts = countsByAddress.get(remoteAddress);
        if (counts == null) {
            return;
        }
        synchronized (counts) {
            if (counts.total > 0) {
                counts.total--;
            }
            if (!wasAuthenticated && counts.unauthenticated > 0) {
                counts.unauthenticated--;
            }
            if (counts.total == 0) {
                countsByAddress.remove(remoteAddress, counts);
            }
        }
    }

    private static final class Counts {
        int total;
        int unauthenticated;
    }
}
