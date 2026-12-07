package com.surya.chat.client;

/**
 * Non-Application launcher entrypoint so the shaded fat JAR starts JavaFX cleanly
 * without requiring explicit {@code --module-path} arguments.
 */
public final class Launcher {

    private Launcher() {
    }

    public static void main(String[] args) {
        ChatApp.main(args);
    }
}
