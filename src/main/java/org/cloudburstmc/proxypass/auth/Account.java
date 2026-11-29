package org.cloudburstmc.proxypass.auth;

import com.google.gson.JsonObject;
import net.lenni0451.commons.httpclient.HttpResponse;
import net.lenni0451.commons.httpclient.requests.impl.GetRequest;
import net.raphimc.minecraftauth.bedrock.BedrockAuthManager;

import javax.annotation.Nullable;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

public record Account(BedrockAuthManager authManager) {

    // The gamerpic CDN only serves widths 64, 208, 424 and 1080, and the full image for any other,
    // so 208 is fetched and scaled down here
    private static final int GAMERPIC_FETCH_SIZE = 208;

    public JsonObject toJson() {
        return BedrockAuthManager.toJson(this.authManager);
    }

    /**
     * "Name (xuid)", as accounts are listed.
     */
    public String name() {
        return AccountIdentity.of(toJson()).toString();
    }

    /**
     * Refreshes the multiplayer token, the only one a login needs, if it has expired.
     */
    public void refreshIfExpired() throws IOException {
        this.authManager.getMinecraftMultiplayerToken().refreshIfExpired();
    }

    /**
     * The account's Xbox Live gamerpic, rounded and scaled to the given size, or null if it has none.
     */
    @Nullable
    public BufferedImage fetchGamerpic(int size) throws IOException {
        String url = this.authManager.getXboxUserProfile().getUpToDate().getSettings().get("AppDisplayPicRaw");
        if (url == null) {
            return null;
        }

        GetRequest request = new GetRequest(url + "&w=" + GAMERPIC_FETCH_SIZE);
        HttpResponse response = this.authManager.getHttpClient().execute(request);
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(response.getContent().getAsBytes()));
        return image == null ? null : round(downscale(image, size), size);
    }

    private static BufferedImage round(BufferedImage source, int size) {
        BufferedImage output = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = output.createGraphics();
        g2.setComposite(AlphaComposite.Src);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setColor(Color.WHITE);
        g2.fill(new RoundRectangle2D.Float(0, 0, size, size, size, size));
        g2.setComposite(AlphaComposite.SrcAtop);
        g2.drawImage(source, 0, 0, null);
        g2.dispose();
        return output;
    }

    private static BufferedImage downscale(BufferedImage source, int size) {
        int width = source.getWidth();
        int height = source.getHeight();

        BufferedImage current = source;
        while (width / 2 > size && height / 2 > size) {
            width /= 2;
            height /= 2;
            current = scale(current, width, height, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }

        return scale(current, size, size, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    }

    private static BufferedImage scale(BufferedImage source, int width, int height, Object interpolation) {
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE);
        Graphics2D g2 = scaled.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.drawImage(source, 0, 0, width, height, null);
        g2.dispose();
        return scaled;
    }
}
