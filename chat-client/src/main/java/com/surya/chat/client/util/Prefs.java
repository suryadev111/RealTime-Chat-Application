package com.surya.chat.client.util;

import java.util.prefs.Preferences;

/**
 * Persists client settings (server host, port, and theme) via {@link Preferences}.
 */
public final class Prefs {

    private static final String KEY_HOST = "server.host";
    private static final String KEY_PORT = "server.port";
    private static final String KEY_THEME = "ui.theme";
    private static final String KEY_SOUND = "notifications.sound";

    public static final String DEFAULT_HOST = "localhost";
    public static final int DEFAULT_PORT = 9090;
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
}
