// SPDX-License-Identifier: AGPL-3.0-or-later
// Teiknar ikonet til TryggUSB.app. Bruk: java Ikon.java <mappe.iconset>

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;

void main(String[] args) throws IOException {
	var folder = new File(args[0]);
	folder.mkdirs();
	for (int size : new int[]{16, 32, 128, 256, 512}) {
		ImageIO.write(draw(size), "png", new File(folder, "icon_" + size + "x" + size + ".png"));
		ImageIO.write(draw(size * 2), "png", new File(folder, "icon_" + size + "x" + size + "@2x.png"));
	}
}

/** Ein USB-plugg med hengelås. Alle mål er i eit rutenett på 1024. */
BufferedImage draw(int size) {
	var image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
	var g = image.createGraphics();
	g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
	g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
	g.scale(size / 1024.0, size / 1024.0);

	g.setPaint(new GradientPaint(0, 100, new Color(0x2E9E78), 0, 924, new Color(0x17543F)));
	g.fill(new RoundRectangle2D.Double(100, 100, 824, 824, 370, 370));

	// Metallet på pluggen, med to hol
	g.setColor(new Color(0xD5E4DD));
	g.fill(new RoundRectangle2D.Double(392, 196, 240, 200, 28, 28));
	g.setColor(new Color(0x1F6F54));
	g.fill(new RoundRectangle2D.Double(442, 252, 52, 60, 12, 12));
	g.fill(new RoundRectangle2D.Double(530, 252, 52, 60, 12, 12));

	// Kroppen
	g.setColor(Color.WHITE);
	g.fill(new RoundRectangle2D.Double(322, 370, 380, 460, 90, 90));

	// Hengelåsen
	g.setColor(new Color(0x17543F));
	g.setStroke(new BasicStroke(38));
	var shackle = new Path2D.Double();
	shackle.moveTo(446, 600);
	shackle.lineTo(446, 545);
	shackle.curveTo(446, 455, 578, 455, 578, 545);
	shackle.lineTo(578, 600);
	g.draw(shackle);
	g.fill(new RoundRectangle2D.Double(402, 588, 220, 164, 44, 44));
	g.dispose();
	return image;
}
