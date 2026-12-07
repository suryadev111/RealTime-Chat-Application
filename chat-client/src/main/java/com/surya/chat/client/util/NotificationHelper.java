package com.surya.chat.client.util;

import javafx.stage.Stage;

import java.awt.Taskbar;
import java.awt.Toolkit;

/**
 * Plays subtle notification sound and requests taskbar user attention when the window is unfocused.
 */
public final class NotificationHelper {

    private NotificationHelper() {
    }

    public static void notifyIfUnfocused(Stage stage, Prefs prefs) {
        if (stage == null || stage.isFocused()) {
            return;
        }
        if (prefs != null && prefs.isSoundEnabled()) {
            try {
                Toolkit.getDefaultToolkit().beep();
            } catch (Throwable ignored) {
            }
        }
        try {
            if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.USER_ATTENTION)) {
                Taskbar.getTaskbar().requestUserAttention(true, false);
            }
        } catch (Throwable ignored) {
        }
    }
}
