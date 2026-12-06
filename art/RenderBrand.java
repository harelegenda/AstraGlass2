import java.awt.*;
import java.awt.geom.Path2D;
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

    public static void main(String[] args) throws Exception {
        BufferedImage mark = emblem();
        save(mark, 320, 320, "drawable-xhdpi/logo.png");
        String[] densities = {"mdpi","hdpi","xhdpi","xxhdpi","xxxhdpi"};
        int[] sizes = {48,72,96,144,192};
        for (int i = 0; i < sizes.length; i++)
            save(mark, sizes[i], sizes[i], "mipmap-"+densities[i]+"/ic_launcher.png");

        BufferedImage banner = ImageIO.read(new File("art/banner-base.png"));
        Graphics2D g = banner.createGraphics();
        g.drawImage(mark.getScaledInstance(276, 276, Image.SCALE_AREA_AVERAGING), 201, 222, null);
        g.dispose();
        save(banner, 1280, 720, "drawable-xxhdpi/banner.png");
        save(banner, 640, 360, "drawable-xhdpi/banner.png");
    }
}
