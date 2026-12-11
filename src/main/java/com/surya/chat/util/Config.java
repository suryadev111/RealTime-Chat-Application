package com.surya.chat.util;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/**
 * Loads server, database, validation, and rate-limit configuration from {@code config.properties}.
 */
public final class Config {

    private static final String DEFAULT_RESOURCE = "/config.properties";

    private final int serverPort;
    private final String dbUrl;
    private final String dbUser;
    private final String dbPassword;
    private final int dbPoolMaxSize;
    private final int idleTimeoutSeconds;
    private final boolean tlsEnabled;
    private final boolean tlsRequired;
    private final int tlsPort;
    private final String tlsKeystorePath;
    private final String tlsKeystorePassword;
    private final String[] tlsProtocols;

    // Validation limits
    private final int usernameMinLength;
    private final int usernameMaxLength;
    private final int passwordMinLength;
    private final int passwordMaxBytes;
    private final int groupNameMinLength;
    private final int groupNameMaxLength;
    private final int messageMaxLength;
    private final int historyMaxLimit;

    // Rate limit & connection limits
    private final int loginAddressMaxFailures;
    private final int loginUsernameMaxFailures;
    private final int loginWindowSeconds;
    private final int loginLockoutSeconds;
    private final int registerAddressMaxPerHour;
    private final int messageRatePerSecond;
    private final int messageBurst;
    private final int messageAbuseMaxRejections;
    private final int messageAbuseWindowSeconds;
    private final int maxConnectionsPerAddress;
    private final int maxUnauthenticatedPerAddress;
    private final int maxPreAuthMalformedLines;
    private final int sessionTokenTtlDays;
    private final int sessionTokenMaxLifetimeDays;
    private final int sessionMaxPerUser;
    private final int outgoingQueueCapacity;
    private final int fileHttpPort;
    private final String fileStorageDir;
    private final long fileMaxBytes;
    private final int fileOrphanTtlMinutes;
    private final int fileUploadRatePerMinute;
    private final int fileMaxConcurrentUploadsPerUser;
    private final int fileHttpThreads;

    private Config(
            int serverPort,
            String dbUrl,
            String dbUser,
            String dbPassword,
            int dbPoolMaxSize,
            int idleTimeoutSeconds,
            boolean tlsEnabled,
            boolean tlsRequired,
            int tlsPort,
            String tlsKeystorePath,
            String tlsKeystorePassword,
            String[] tlsProtocols,
            int usernameMinLength,
            int usernameMaxLength,
            int passwordMinLength,
            int passwordMaxBytes,
            int groupNameMinLength,
            int groupNameMaxLength,
            int messageMaxLength,
            int historyMaxLimit,
            int loginAddressMaxFailures,
            int loginUsernameMaxFailures,
            int loginWindowSeconds,
            int loginLockoutSeconds,
            int registerAddressMaxPerHour,
            int messageRatePerSecond,
            int messageBurst,
            int messageAbuseMaxRejections,
            int messageAbuseWindowSeconds,
            int maxConnectionsPerAddress,
            int maxUnauthenticatedPerAddress,
            int maxPreAuthMalformedLines,
            int sessionTokenTtlDays,
            int sessionTokenMaxLifetimeDays,
            int sessionMaxPerUser,
            int outgoingQueueCapacity,
            int fileHttpPort,
            String fileStorageDir,
            long fileMaxBytes,
            int fileOrphanTtlMinutes,
            int fileUploadRatePerMinute,
            int fileMaxConcurrentUploadsPerUser,
            int fileHttpThreads) {
        this.serverPort = serverPort;
        this.dbUrl = dbUrl;
        this.dbUser = dbUser;
        this.dbPassword = dbPassword;
        this.dbPoolMaxSize = dbPoolMaxSize;
        this.idleTimeoutSeconds = idleTimeoutSeconds;
        this.tlsEnabled = tlsEnabled;
        this.tlsRequired = tlsRequired;
        this.tlsPort = tlsPort;
        this.tlsKeystorePath = tlsKeystorePath;
        this.tlsKeystorePassword = tlsKeystorePassword;
        this.tlsProtocols = tlsProtocols;
        this.usernameMinLength = usernameMinLength;
        this.usernameMaxLength = usernameMaxLength;
        this.passwordMinLength = passwordMinLength;
        this.passwordMaxBytes = passwordMaxBytes;
        this.groupNameMinLength = groupNameMinLength;
        this.groupNameMaxLength = groupNameMaxLength;
        this.messageMaxLength = messageMaxLength;
        this.historyMaxLimit = historyMaxLimit;
        this.loginAddressMaxFailures = loginAddressMaxFailures;
        this.loginUsernameMaxFailures = loginUsernameMaxFailures;
        this.loginWindowSeconds = loginWindowSeconds;
        this.loginLockoutSeconds = loginLockoutSeconds;
        this.registerAddressMaxPerHour = registerAddressMaxPerHour;
        this.messageRatePerSecond = messageRatePerSecond;
        this.messageBurst = messageBurst;
        this.messageAbuseMaxRejections = messageAbuseMaxRejections;
        this.messageAbuseWindowSeconds = messageAbuseWindowSeconds;
        this.maxConnectionsPerAddress = maxConnectionsPerAddress;
        this.maxUnauthenticatedPerAddress = maxUnauthenticatedPerAddress;
        this.maxPreAuthMalformedLines = maxPreAuthMalformedLines;
        this.sessionTokenTtlDays = sessionTokenTtlDays;
        this.sessionTokenMaxLifetimeDays = sessionTokenMaxLifetimeDays;
        this.sessionMaxPerUser = sessionMaxPerUser;
        this.outgoingQueueCapacity = outgoingQueueCapacity;
        this.fileHttpPort = fileHttpPort;
        this.fileStorageDir = fileStorageDir;
        this.fileMaxBytes = fileMaxBytes;
        this.fileOrphanTtlMinutes = fileOrphanTtlMinutes;
        this.fileUploadRatePerMinute = fileUploadRatePerMinute;
        this.fileMaxConcurrentUploadsPerUser = fileMaxConcurrentUploadsPerUser;
        this.fileHttpThreads = fileHttpThreads;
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

        String url = props.getProperty("db.url", "").trim();
        if (url.isEmpty()) {
            throw new IllegalStateException("db.url must be configured in config.properties");
        }

        String keystore = props.getProperty("server.tls.keystore", "").trim();
        if (keystore.isEmpty()) {
            keystore = props.getProperty("server.tls.keystorePath", "").trim();
        }
        String[] protocols = parseProtocols(props.getProperty("server.tls.protocols", "TLSv1.3,TLSv1.2"));

        return new Config(
                intProp(props, "server.port", 9090),
                url,
                props.getProperty("db.user", "").trim(),
                props.getProperty("db.password", ""),
                intProp(props, "db.pool.maxSize", 10),
                intProp(props, "server.idleTimeoutSeconds", 60),
                Boolean.parseBoolean(props.getProperty("server.tls.enabled", "false").trim()),
                Boolean.parseBoolean(props.getProperty("server.tls.required", "false").trim()),
                intProp(props, "server.tls.port", 9443),
                keystore,
                props.getProperty("server.tls.keystorePassword", ""),
                protocols,
                intProp(props, "validation.username.min", 3),
                intProp(props, "validation.username.max", 30),
                intProp(props, "validation.password.min", 8),
                intProp(props, "validation.password.maxBytes", 72),
                intProp(props, "validation.groupName.min", 3),
                intProp(props, "validation.groupName.max", 50),
                intProp(props, "validation.message.max", 4000),
                intProp(props, "validation.history.max", 200),
                intProp(props, "ratelimit.login.addressMaxFailures", 5),
                intProp(props, "ratelimit.login.usernameMaxFailures", 10),
                intProp(props, "ratelimit.login.windowSeconds", 60),
                intProp(props, "ratelimit.login.lockoutSeconds", 60),
                intProp(props, "ratelimit.register.addressMaxPerHour", 5),
                intProp(props, "ratelimit.message.ratePerSecond", 5),
                intProp(props, "ratelimit.message.burst", 10),
                intProp(props, "ratelimit.message.abuseMaxRejections", 50),
                intProp(props, "ratelimit.message.abuseWindowSeconds", 60),
                intProp(props, "ratelimit.connection.maxPerAddress", 20),
                intProp(props, "ratelimit.connection.maxUnauthenticatedPerAddress", 5),
                intProp(props, "ratelimit.preauth.maxMalformedLines", 3),
                intProp(props, "session.tokenTtlDays", 7),
                intProp(props, "session.tokenMaxLifetimeDays", 30),
                intProp(props, "session.maxPerUser", 5),
                intProp(props, "server.outgoingQueueCapacity", 256),
                intProp(props, "file.http.port", 9091),
                props.getProperty("file.storage.dir", "data/attachments").trim(),
                longProp(props, "file.maxBytes", 10_485_760L),
                intProp(props, "file.orphanTtlMinutes", 60),
                intProp(props, "file.uploadRatePerMinute", 10),
                intProp(props, "file.maxConcurrentUploadsPerUser", 2),
                intProp(props, "file.http.threads", 8)
        );
    }

    private static long longProp(Properties props, String key, long defaultValue) {
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return Long.parseLong(raw.trim());
    }

    public static Config of(int serverPort, String dbUrl, String dbUser, String dbPassword, int dbPoolMaxSize) {
        return builder(serverPort, dbUrl, dbUser, dbPassword, dbPoolMaxSize).build();
    }

    public static Builder builder(int serverPort, String dbUrl, String dbUser, String dbPassword, int dbPoolMaxSize) {
        return new Builder(serverPort, dbUrl, dbUser, dbPassword, dbPoolMaxSize);
    }

    private static int intProp(Properties props, String key, int defaultValue) {
        String raw = props.getProperty(key);
        if (raw == null || raw.isBlank()) {
            return defaultValue;
        }
        return Integer.parseInt(raw.trim());
    }

    private static String[] parseProtocols(String raw) {
        if (raw == null || raw.isBlank()) {
            return new String[]{"TLSv1.3", "TLSv1.2"};
        }
        return java.util.Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    public int getServerPort() { return serverPort; }
    public String getDbUrl() { return dbUrl; }
    public String getDbUser() { return dbUser; }
    public String getDbPassword() { return dbPassword; }
    public int getDbPoolMaxSize() { return dbPoolMaxSize; }
    public int getIdleTimeoutSeconds() { return idleTimeoutSeconds; }
    public boolean isTlsEnabled() { return tlsEnabled; }
    public boolean isTlsRequired() { return tlsRequired; }
    public int getTlsPort() { return tlsPort; }
    public String getTlsKeystorePath() { return tlsKeystorePath; }
    public String getTlsKeystorePassword() { return tlsKeystorePassword; }
    public String[] getTlsProtocols() { return tlsProtocols.clone(); }
    public int getUsernameMinLength() { return usernameMinLength; }
    public int getUsernameMaxLength() { return usernameMaxLength; }
    public int getPasswordMinLength() { return passwordMinLength; }
    public int getPasswordMaxBytes() { return passwordMaxBytes; }
    public int getGroupNameMinLength() { return groupNameMinLength; }
    public int getGroupNameMaxLength() { return groupNameMaxLength; }
    public int getMessageMaxLength() { return messageMaxLength; }
    public int getHistoryMaxLimit() { return historyMaxLimit; }
    public int getLoginAddressMaxFailures() { return loginAddressMaxFailures; }
    public int getLoginUsernameMaxFailures() { return loginUsernameMaxFailures; }
    public int getLoginWindowSeconds() { return loginWindowSeconds; }
    public int getLoginLockoutSeconds() { return loginLockoutSeconds; }
    public int getRegisterAddressMaxPerHour() { return registerAddressMaxPerHour; }
    public int getMessageRatePerSecond() { return messageRatePerSecond; }
    public int getMessageBurst() { return messageBurst; }
    public int getMessageAbuseMaxRejections() { return messageAbuseMaxRejections; }
    public int getMessageAbuseWindowSeconds() { return messageAbuseWindowSeconds; }
    public int getMaxConnectionsPerAddress() { return maxConnectionsPerAddress; }
    public int getMaxUnauthenticatedPerAddress() { return maxUnauthenticatedPerAddress; }
    public int getMaxPreAuthMalformedLines() { return maxPreAuthMalformedLines; }
    public int getSessionTokenTtlDays() { return sessionTokenTtlDays; }
    public int getSessionTokenMaxLifetimeDays() { return sessionTokenMaxLifetimeDays; }
    public int getSessionMaxPerUser() { return sessionMaxPerUser; }
    public int getOutgoingQueueCapacity() { return outgoingQueueCapacity; }
    public int getFileHttpPort() { return fileHttpPort; }
    public String getFileStorageDir() { return fileStorageDir; }
    public long getFileMaxBytes() { return fileMaxBytes; }
    public int getFileOrphanTtlMinutes() { return fileOrphanTtlMinutes; }
    public int getFileUploadRatePerMinute() { return fileUploadRatePerMinute; }
    public int getFileMaxConcurrentUploadsPerUser() { return fileMaxConcurrentUploadsPerUser; }
    public int getFileHttpThreads() { return fileHttpThreads; }

    public static final class Builder {
        private final int serverPort;
        private final String dbUrl;
        private final String dbUser;
        private final String dbPassword;
        private final int dbPoolMaxSize;
        private int idleTimeoutSeconds = 60;
        private boolean tlsEnabled = false;
        private boolean tlsRequired = false;
        private int tlsPort = 9443;
        private String tlsKeystorePath = "";
        private String tlsKeystorePassword = "";
        private String[] tlsProtocols = new String[]{"TLSv1.3", "TLSv1.2"};
        private int usernameMinLength = 3;
        private int usernameMaxLength = 30;
        private int passwordMinLength = 8;
        private int passwordMaxBytes = 72;
        private int groupNameMinLength = 3;
        private int groupNameMaxLength = 50;
        private int messageMaxLength = 4000;
        private int historyMaxLimit = 200;
        private int loginAddressMaxFailures = 5;
        private int loginUsernameMaxFailures = 10;
        private int loginWindowSeconds = 60;
        private int loginLockoutSeconds = 60;
        private int registerAddressMaxPerHour = 5;
        private int messageRatePerSecond = 5;
        private int messageBurst = 10;
        private int messageAbuseMaxRejections = 50;
        private int messageAbuseWindowSeconds = 60;
        private int maxConnectionsPerAddress = 20;
        private int maxUnauthenticatedPerAddress = 5;
        private int maxPreAuthMalformedLines = 3;
        private int sessionTokenTtlDays = 7;
        private int sessionTokenMaxLifetimeDays = 30;
        private int sessionMaxPerUser = 5;
        private int outgoingQueueCapacity = 256;
        private int fileHttpPort = 0;
        private String fileStorageDir = "target/test-attachments";
        private long fileMaxBytes = 10_485_760L;
        private int fileOrphanTtlMinutes = 60;
        private int fileUploadRatePerMinute = 10;
        private int fileMaxConcurrentUploadsPerUser = 2;
        private int fileHttpThreads = 4;

        private Builder(int serverPort, String dbUrl, String dbUser, String dbPassword, int dbPoolMaxSize) {
            this.serverPort = serverPort;
            this.dbUrl = dbUrl;
            this.dbUser = dbUser;
            this.dbPassword = dbPassword;
            this.dbPoolMaxSize = dbPoolMaxSize;
        }

        public Builder idleTimeoutSeconds(int v) { this.idleTimeoutSeconds = v; return this; }
        public Builder tls(boolean enabled, String keystorePath, String keystorePassword) {
            return tls(enabled, false, 9443, keystorePath, keystorePassword, new String[]{"TLSv1.3", "TLSv1.2"});
        }

        public Builder tls(boolean enabled, boolean required, int tlsPort, String keystorePath,
                           String keystorePassword, String... protocols) {
            this.tlsEnabled = enabled;
            this.tlsRequired = required;
            this.tlsPort = tlsPort;
            this.tlsKeystorePath = keystorePath != null ? keystorePath : "";
            this.tlsKeystorePassword = keystorePassword != null ? keystorePassword : "";
            if (protocols != null && protocols.length > 0) {
                this.tlsProtocols = protocols.clone();
            }
            return this;
        }
        public Builder loginAddressMaxFailures(int v) { this.loginAddressMaxFailures = v; return this; }
        public Builder loginUsernameMaxFailures(int v) { this.loginUsernameMaxFailures = v; return this; }
        public Builder loginWindowSeconds(int v) { this.loginWindowSeconds = v; return this; }
        public Builder loginLockoutSeconds(int v) { this.loginLockoutSeconds = v; return this; }
        public Builder registerAddressMaxPerHour(int v) { this.registerAddressMaxPerHour = v; return this; }
        public Builder messageRatePerSecond(int v) { this.messageRatePerSecond = v; return this; }
        public Builder messageBurst(int v) { this.messageBurst = v; return this; }
        public Builder messageAbuseMaxRejections(int v) { this.messageAbuseMaxRejections = v; return this; }
        public Builder messageAbuseWindowSeconds(int v) { this.messageAbuseWindowSeconds = v; return this; }
        public Builder maxConnectionsPerAddress(int v) { this.maxConnectionsPerAddress = v; return this; }
        public Builder maxUnauthenticatedPerAddress(int v) { this.maxUnauthenticatedPerAddress = v; return this; }
        public Builder maxPreAuthMalformedLines(int v) { this.maxPreAuthMalformedLines = v; return this; }
        public Builder sessionTokenTtlDays(int v) { this.sessionTokenTtlDays = v; return this; }
        public Builder sessionTokenMaxLifetimeDays(int v) { this.sessionTokenMaxLifetimeDays = v; return this; }
        public Builder sessionMaxPerUser(int v) { this.sessionMaxPerUser = v; return this; }
        public Builder outgoingQueueCapacity(int v) { this.outgoingQueueCapacity = v; return this; }
        public Builder fileHttpPort(int v) { this.fileHttpPort = v; return this; }
        public Builder fileStorageDir(String v) { this.fileStorageDir = v; return this; }
        public Builder fileMaxBytes(long v) { this.fileMaxBytes = v; return this; }
        public Builder fileOrphanTtlMinutes(int v) { this.fileOrphanTtlMinutes = v; return this; }
        public Builder fileUploadRatePerMinute(int v) { this.fileUploadRatePerMinute = v; return this; }
        public Builder fileMaxConcurrentUploadsPerUser(int v) { this.fileMaxConcurrentUploadsPerUser = v; return this; }
        public Builder fileHttpThreads(int v) { this.fileHttpThreads = v; return this; }

        public Config build() {
            return new Config(
                    serverPort, dbUrl, dbUser, dbPassword, dbPoolMaxSize, idleTimeoutSeconds,
                    tlsEnabled, tlsRequired, tlsPort, tlsKeystorePath, tlsKeystorePassword, tlsProtocols,
                    usernameMinLength, usernameMaxLength, passwordMinLength, passwordMaxBytes,
                    groupNameMinLength, groupNameMaxLength, messageMaxLength, historyMaxLimit,
                    loginAddressMaxFailures, loginUsernameMaxFailures, loginWindowSeconds, loginLockoutSeconds,
                    registerAddressMaxPerHour, messageRatePerSecond, messageBurst,
                    messageAbuseMaxRejections, messageAbuseWindowSeconds,
                    maxConnectionsPerAddress, maxUnauthenticatedPerAddress, maxPreAuthMalformedLines,
                    sessionTokenTtlDays, sessionTokenMaxLifetimeDays, sessionMaxPerUser, outgoingQueueCapacity,
                    fileHttpPort, fileStorageDir, fileMaxBytes, fileOrphanTtlMinutes,
                    fileUploadRatePerMinute, fileMaxConcurrentUploadsPerUser, fileHttpThreads
            );
        }
    }
}
