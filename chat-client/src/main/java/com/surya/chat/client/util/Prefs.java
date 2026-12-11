package com.surya.chat.client.util;

import java.util.prefs.Preferences;

/**
 * Persists client settings (server host, port, and theme) via {@link Preferences}.
 */
public final class Prefs {

    private static final String KEY_HOST = "server.host";
    private static final String KEY_PORT = "server.port";
    private static final String KEY_FILE_PORT = "server.filePort";
    private static final String KEY_THEME = "ui.theme";
    private static final String KEY_SOUND = "notifications.sound";
    private static final String KEY_TLS = "server.tls";
    private static final String KEY_TRUSTED_CERT = "server.tls.trustedCert";
    private static final String KEY_SEND_READ_RECEIPTS = "privacy.sendReadReceipts";
    private static final String KEY_DESKTOP_NOTIF = "notifications.desktop";
    private static final String KEY_NOTIFY_MENTIONS = "notifications.mentionsOnly";
    private static final String KEY_UNARCHIVE_ON_MSG = "conversations.unarchiveOnMessage";

    public static final String DEFAULT_HOST = "localhost";
    public static final int DEFAULT_PORT = 9090;
    public static final int DEFAULT_FILE_PORT = 9091;
    public static final String DEFAULT_THEME = "dark";
    public static final boolean DEFAULT_SOUND = true;

    private final Preferences prefs;

    public Prefs() {
        this.prefs = Preferences.userNodeForPackage(Prefs.class);
    }

    public String getHost() {
        return prefs.get(KEY_HOST, DEFAULT_HOST);
    }

    public void setHost(String host) {
        prefs.put(KEY_HOST, host);
    }

    public int getPort() {
        return prefs.getInt(KEY_PORT, DEFAULT_PORT);
    }

    public void setPort(int port) {
        prefs.putInt(KEY_PORT, port);
    }

    public int getFilePort() {
        return prefs.getInt(KEY_FILE_PORT, DEFAULT_FILE_PORT);
    }

    public void setFilePort(int filePort) {
        prefs.putInt(KEY_FILE_PORT, filePort);
    }

    public String getTheme() {
        return prefs.get(KEY_THEME, DEFAULT_THEME);
    }

    public void setTheme(String theme) {
        prefs.put(KEY_THEME, theme);
    }

    public boolean isSoundEnabled() {
        return prefs.getBoolean(KEY_SOUND, DEFAULT_SOUND);
    }

    public void setSoundEnabled(boolean enabled) {
        prefs.putBoolean(KEY_SOUND, enabled);
    }

    public static boolean isLocalHost(String host) {
        if (host == null) {
            return true;
        }
        String trimmed = host.trim();
        return trimmed.isEmpty()
                || "localhost".equalsIgnoreCase(trimmed)
                || "127.0.0.1".equals(trimmed)
                || "::1".equals(trimmed)
                || "[::1]".equals(trimmed);
    }

    /**
     * Defaults to ON only when the saved host is not localhost or 127.0.0.1.
     */
    public boolean isTlsEnabled() {
        String raw = prefs.get(KEY_TLS, null);
        if (raw != null) {
            return Boolean.parseBoolean(raw);
        }
        return !isLocalHost(getHost());
    }

    public void setTlsEnabled(boolean enabled) {
        prefs.put(KEY_TLS, String.valueOf(enabled));
    }

    public void clearTlsPreference() {
        prefs.remove(KEY_TLS);
    }

    public String getTrustedCertPath() {
        return prefs.get(KEY_TRUSTED_CERT, "");
    }

    public void setTrustedCertPath(String path) {
        prefs.put(KEY_TRUSTED_CERT, path != null ? path.trim() : "");
    }

    public boolean isSendReadReceipts() {
        return prefs.getBoolean(KEY_SEND_READ_RECEIPTS, true);
    }

    public void setSendReadReceipts(boolean enabled) {
        prefs.putBoolean(KEY_SEND_READ_RECEIPTS, enabled);
    }

    public boolean isDesktopNotifications() {
        return prefs.getBoolean(KEY_DESKTOP_NOTIF, false);
    }

    public void setDesktopNotifications(boolean enabled) {
        prefs.putBoolean(KEY_DESKTOP_NOTIF, enabled);
    }

    public boolean isNotifyMentionsOrDms() {
        return prefs.getBoolean(KEY_NOTIFY_MENTIONS, false);
    }

    public void setNotifyMentionsOrDms(boolean enabled) {
        prefs.putBoolean(KEY_NOTIFY_MENTIONS, enabled);
    }

    public boolean isUnarchiveOnMessage() {
        return prefs.getBoolean(KEY_UNARCHIVE_ON_MSG, false);
    }

    public void setUnarchiveOnMessage(boolean enabled) {
        prefs.putBoolean(KEY_UNARCHIVE_ON_MSG, enabled);
    }
}
