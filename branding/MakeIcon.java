import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

// From the repository root: java branding/MakeIcon.java
class MakeIcon {
    static BufferedImage resize(BufferedImage src, int size) {
        while (src.getWidth() > size) {
            int n = Math.max(size, src.getWidth() / 2);
            var dst = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
            var g = dst.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(src, 0, 0, n, n, null);
            g.dispose();
            src = dst;
        }
        return src;
    }

    static void save(BufferedImage image, String path) throws Exception {
        ImageIO.write(image, "png", new File(path));
    }

    static BufferedImage mask(BufferedImage image, boolean circle) {
        int n = image.getWidth();
        var dst = new BufferedImage(n, n, BufferedImage.TYPE_INT_ARGB);
        var g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new TexturePaint(image, new Rectangle(n, n)));
        g.fill(circle ? new Ellipse2D.Double(0, 0, n, n) :
            new RoundRectangle2D.Double(0, 0, n, n, n * 0.43, n * 0.43));
        g.dispose();
        return dst;
    }

    public static void main(String[] args) throws Exception {
        var art = ImageIO.read(new File("branding/yijing-concept-05.png"));
        if (art.getWidth() != art.getHeight() || art.getWidth() < 1024) throw new IllegalArgumentException();
        var square = resize(art, 1024);
        save(square, "branding/logo-final-square-1024.png");
        save(mask(square, false), "branding/logo-final-1024.png");
        save(mask(resize(art, 512), false), "branding/logo-final-512.png");
        String[] names = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] sizes = {108, 162, 216, 324, 432};
        for (int i = 0; i < sizes.length; i++) {
            // Android masks the centre 72dp of a 108dp layer. Extend only the outer
            // bleed so the launcher can animate without clipping the character.
            int n = sizes[i], pad = n / 6, visible = n - 2 * pad;
            var face = resize(art, visible);
            var layer = new BufferedImage(n, n, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
                layer.setRGB(x, y, face.getRGB(Math.max(0, Math.min(visible-1, x-pad)),
                                                Math.max(0, Math.min(visible-1, y-pad))));
            }
            save(layer, "app/src/main/res/drawable-" + names[i] + "/ic_launcher_foreground.png");
            if (n == 432) save(mask(face, true), "branding/preview-adaptive.png");
        }
    }
}
