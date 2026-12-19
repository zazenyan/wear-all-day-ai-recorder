import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

public class MakeIcon {
    public static void main(String[] args) throws Exception {
        int size = 192;
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

        // Teal-emerald circular gradient background
        GradientPaint bg = new GradientPaint(
                0, 0, new Color(0x10, 0xB9, 0x81),
                size, size, new Color(0x0F, 0x76, 0x6E)
        );
        g.setPaint(bg);
        g.fill(new Ellipse2D.Double(4, 4, size - 8, size - 8));

        g.setStroke(new BasicStroke(3f));
        g.setColor(new Color(255, 255, 255, 45));
        g.draw(new Ellipse2D.Double(7, 7, size - 14, size - 14));

        // Crisp white microphone capsule
        double cx = size / 2.0;
        g.setColor(Color.WHITE);
        double micW = 38;
        double micH = 66;
        g.fill(new RoundRectangle2D.Double(cx - micW / 2.0, 42, micW, micH, micW, micW));

        // U-shaped cradle + stand
        g.setStroke(new BasicStroke(10f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(new Arc2D.Double(cx - 34, 62, 68, 62, 180, 180, Arc2D.OPEN));
        g.draw(new Line2D.Double(cx, 124, cx, 146));
        g.draw(new Line2D.Double(cx - 22, 146, cx + 22, 146));

        // Subtle sound wave arcs on left & right
        g.setStroke(new BasicStroke(6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.setColor(new Color(255, 255, 255, 190));
        g.draw(new Arc2D.Double(cx - 60, 56, 26, 48, 120, 120, Arc2D.OPEN));
        g.draw(new Arc2D.Double(cx + 34, 56, 26, 48, -60, 120, Arc2D.OPEN));

        g.dispose();

        File outDir = new File(args[0]);
        outDir.mkdirs();
        ImageIO.write(img, "PNG", new File(outDir, "ic_launcher.png"));
        ImageIO.write(img, "PNG", new File(outDir, "ic_launcher_round.png"));
        System.out.println("Generated WatchMemo icons in " + outDir.getAbsolutePath());
    }
}
