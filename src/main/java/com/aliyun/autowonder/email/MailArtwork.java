package com.aliyun.autowonder.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Optional;

/** Tint the transparent masks locally so the email needs neither remote images nor SVG support. */
final class MailArtwork {
    private static final Logger LOGGER = LoggerFactory.getLogger(MailArtwork.class);

    private MailArtwork() {}

    static Optional<byte[]> tinted(String name, String ink) {
        return tinted(name, ink, "png");
    }

    static Optional<byte[]> tinted(String name, String ink, String format) {
        try (var stream = new ClassPathResource("mail/" + name + ".png").getInputStream()) {
            var image = ImageIO.read(stream);
            if (image == null) throw new IOException("Unreadable PNG");
            var brush = image.createGraphics();
            try {
                brush.setComposite(AlphaComposite.SrcIn);
                brush.setColor(Color.decode(ink));
                brush.fillRect(0, 0, image.getWidth(), image.getHeight());
            } finally {
                brush.dispose();
            }
            var buffer = new ByteArrayOutputStream();
            if (!ImageIO.write(image, format, buffer)) throw new IOException("No " + format + " writer");
            return Optional.of(buffer.toByteArray());
        } catch (IOException e) {
            LOGGER.warn("Omitting mail artwork {} ({})", name, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
