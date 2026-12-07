package com.surya.chat.client.util;

import javafx.scene.control.Label;
import javafx.scene.layout.StackPane;

/**
 * Builds circular letter avatars styled purely via CSS classes.
 */
public final class AvatarFactory {

    private static final int PALETTE_COUNT = 6;

    private AvatarFactory() {
    }

    public static StackPane createAvatar(String name, double sizePx) {
        StackPane container = new StackPane();
        container.setMinSize(sizePx, sizePx);
        container.setPrefSize(sizePx, sizePx);
        container.setMaxSize(sizePx, sizePx);
        container.getStyleClass().addAll("avatar-circle", colorClassFor(name));

        Label letter = new Label(initialFor(name));
        letter.getStyleClass().add("avatar-letter");
        container.getChildren().add(letter);
        return container;
    }

    public static void applyAvatar(StackPane container, Label letterLabel, String name) {
        container.getStyleClass().removeIf(cls -> cls.startsWith("avatar-color-"));
        if (!container.getStyleClass().contains("avatar-circle")) {
            container.getStyleClass().add("avatar-circle");
        }
        container.getStyleClass().add(colorClassFor(name));
        letterLabel.setText(initialFor(name));
    }

    private static String colorClassFor(String name) {
        if (name == null || name.isBlank()) {
            return "avatar-color-0";
        }
        int bucket = Math.floorMod(name.hashCode(), PALETTE_COUNT);
        return "avatar-color-" + bucket;
    }

    private static String initialFor(String name) {
        if (name == null || name.isBlank()) {
            return "?";
        }
        return name.substring(0, 1).toUpperCase();
    }
}
