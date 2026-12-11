package com.surya.chat.client.util;

import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads bundled Twemoji PNG reaction icons for the allowed emoji strings,
 * with a text fallback if an image resource is unavailable.
 */
public final class EmojiAssets {

    public static final List<String> ALLOWED_EMOJIS = List.of(
            "\uD83D\uDC4D", // 👍
            "\u2764\uFE0F", // ❤️
            "\uD83D\uDE02", // 😂
            "\uD83D\uDE2E", // 😮
            "\uD83D\uDE22", // 😢
            "\uD83D\uDE4F"  // 🙏
    );

    private static final Map<String, String> EMOJI_FILES = Map.of(
            "\uD83D\uDC4D", "1f44d.png",
            "\u2764\uFE0F", "2764.png",
            "\uD83D\uDE02", "1f602.png",
            "\uD83D\uDE2E", "1f62e.png",
            "\uD83D\uDE22", "1f622.png",
            "\uD83D\uDE4F", "1f64f.png"
    );

    private static final Map<String, Image> CACHE = new ConcurrentHashMap<>();

    private EmojiAssets() {
    }

    public static Node createIcon(String emoji, double size) {
        String filename = EMOJI_FILES.get(emoji);
        if (filename != null) {
            Image img = CACHE.computeIfAbsent(filename, fn -> {
                try (InputStream in = EmojiAssets.class.getResourceAsStream("/com/surya/chat/client/emoji/" + fn)) {
                    return in != null ? new Image(in, size * 2, size * 2, true, true) : null;
                } catch (Exception e) {
                    return null;
                }
            });
            if (img != null && !img.isError()) {
                ImageView iv = new ImageView(img);
                iv.setFitWidth(size);
                iv.setFitHeight(size);
                iv.setPreserveRatio(true);
                iv.setSmooth(true);
                return iv;
            }
        }
        Label fallback = new Label(emoji != null ? emoji : "");
        fallback.setStyle("-fx-font-size: " + Math.round(size) + "px;");
        return fallback;
    }
}
