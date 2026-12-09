import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.Ellipse2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Run from the repository root with JDK 17. All coordinates use the original artwork. */
class RenderBrand {
    static final File RES = new File("app/src/main/res");
    static final int ARGB = BufferedImage.TYPE_INT_ARGB;

    static Path2D star() {
        Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        path.moveTo(160, 64);
        path.lineTo(184, 132);
        path.lineTo(250, 141);
        path.lineTo(201, 188);
        path.lineTo(216, 264);
        path.lineTo(160, 228);
        path.lineTo(104, 264);
        path.lineTo(119, 188);
        path.lineTo(68, 141);
        path.lineTo(137, 132);
        path.closePath();
        path.moveTo(151, 150);
        path.lineTo(176, 166);
        path.lineTo(151, 182);
        path.closePath();
        return path;
    }

    // Remap each row of the original glass gradient onto the new silhouette.
    static BufferedImage emblem() throws Exception {
        BufferedImage palette = ImageIO.read(new File("art/glass-palette.png"));
        Path2D shape = star();
        BufferedImage image = new BufferedImage(1280, 1280, ARGB);
        for (int y = 256; y < 1056; y++) {
            int[] colors = new int[320];
            int count = 0;
            for (int x = 0; x < 320; x++) {
                int color = palette.getRGB(x, Math.max(65, Math.min(261, y / 4)));
                if ((color >>> 24) >= 245) colors[count++] = color | 0xff000000;
            }
            if (count == 0) continue;
            int left = 272, right = 999;
            double row = (y + 0.5) / 4;
            while (left <= right && !shape.contains((left + 0.5) / 4, row)) left++;
            while (right > left && !shape.contains((right + 0.5) / 4, row)) right--;
            for (int x = left; x <= right; x++) {
                if (shape.contains((x + 0.5) / 4, row))
                    image.setRGB(x, y, colors[(x-left)*(count-1)/Math.max(1,right-left)]);
            }
        }
        return image;
    }

    static void save(BufferedImage image, int w, int h, String file) throws Exception {
        BufferedImage output = new BufferedImage(w, h, ARGB);
        Graphics2D g = output.createGraphics();
        g.drawImage(image.getScaledInstance(w, h, Image.SCALE_AREA_AVERAGING), 0, 0, null);
        g.dispose();
        ImageIO.write(output, "png", new File(RES, file));
    }

    // Same top-to-bottom night-blue gradient and centered glow as ic_launcher_background.xml.
    static BufferedImage launcher(BufferedImage mark, boolean round) {
        int size = 1280;
        BufferedImage image = new BufferedImage(size, size, ARGB);
        Graphics2D g = image.createGraphics();
        g.setPaint(new LinearGradientPaint(0, 0, 0, size,
                new float[] {0f, .5f, 1f},
                new Color[] {new Color(0x050B18), new Color(0x0A1440), new Color(0x0A1753)}));
        g.fillRect(0, 0, size, size);
        g.setPaint(new RadialGradientPaint(size / 2f, size / 2f, size * .65f,
                new float[] {0f, 1f},
                new Color[] {new Color(0x280FB5BA, true), new Color(0x000FB5BA, true)}));
        g.fillRect(0, 0, size, size);
        g.drawImage(mark.getScaledInstance(size, size, Image.SCALE_AREA_AVERAGING), 0, 0, null);
        if (round) {
            BufferedImage mask = new BufferedImage(size, size, ARGB);
            Graphics2D mg = mask.createGraphics();
            mg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            mg.setColor(Color.WHITE);
            mg.fill(new Ellipse2D.Float(0, 0, size, size));
            mg.dispose();
            g.setComposite(AlphaComposite.DstIn);
            g.drawImage(mask, 0, 0, null);
        }
        g.dispose();
        return image;
    }

    public static void main(String[] args) throws Exception {
        // Regenerate launcher assets without touching the transparent logo or TV banners.
        boolean launcherOnly = args.length == 1 && args[0].equals("--launcher-only");
        BufferedImage mark = launcherOnly
                ? ImageIO.read(new File(RES, "drawable-xhdpi/logo.png")) : emblem();
        if (!launcherOnly) save(mark, 320, 320, "drawable-xhdpi/logo.png");
        BufferedImage square = launcher(mark, false);
        BufferedImage round = launcher(mark, true);
        String[] densities = {"mdpi","hdpi","xhdpi","xxhdpi","xxxhdpi"};
        int[] sizes = {48,72,96,144,192};
        for (int i = 0; i < sizes.length; i++) {
            save(square, sizes[i], sizes[i], "mipmap-"+densities[i]+"/ic_launcher.png");
            save(round, sizes[i], sizes[i], "mipmap-"+densities[i]+"/ic_launcher_round.png");
        }
        if (launcherOnly) return;

        BufferedImage banner = ImageIO.read(new File("art/banner-base.png"));
        Graphics2D g = banner.createGraphics();
        g.drawImage(mark.getScaledInstance(276, 276, Image.SCALE_AREA_AVERAGING), 201, 222, null);
        g.dispose();
        save(banner, 1280, 720, "drawable-xxhdpi/banner.png");
        save(banner, 640, 360, "drawable-xhdpi/banner.png");
    }
}
