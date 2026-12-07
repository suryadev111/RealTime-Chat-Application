package com.surya.chat.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Loads server and database configuration from {@code config.properties}.
 */
public final class Config {

    private static final String DEFAULT_RESOURCE = "/config.properties";

    private final int serverPort;
    private final String dbUrl;
    private final String dbUser;
    private final String dbPassword;
    private final int dbPoolMaxSize;

    private Config(int serverPort, String dbUrl, String dbUser, String dbPassword, int dbPoolMaxSize) {
        this.serverPort = serverPort;
        this.dbUrl = dbUrl;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
        this.dbPoolMaxSize = dbPoolMaxSize;
    }

    public static Config load() {
        Properties props = new Properties();
        try (InputStream in = Config.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + DEFAULT_RESOURCE + " on classpath");
            }
            props.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load " + DEFAULT_RESOURCE, e);
        }

        int port = Integer.parseInt(props.getProperty("server.port", "9090").trim());
        String url = props.getProperty("db.url", "").trim();
        String user = props.getProperty("db.user", "").trim();
        String password = props.getProperty("db.password", "");
        int poolMaxSize = Integer.parseInt(props.getProperty("db.pool.maxSize", "10").trim());

        if (url.isEmpty()) {
            throw new IllegalStateException("db.url must be configured in config.properties");
        }
        return new Config(port, url, user, password, poolMaxSize);
    }

    public static Config of(int serverPort, String dbUrl, String dbUser, String dbPassword, int dbPoolMaxSize) {
        return new Config(serverPort, dbUrl, dbUser, dbPassword, dbPoolMaxSize);
    }

    public int getServerPort() {
        return serverPort;
    }

    public String getDbUrl() {
        return dbUrl;
    }

    public String getDbUser() {
        return dbUser;
    }

    public String getDbPassword() {
        return dbPassword;
    }

    public int getDbPoolMaxSize() {
        return dbPoolMaxSize;
    }
}
