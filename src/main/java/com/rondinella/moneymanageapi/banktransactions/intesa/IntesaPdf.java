package com.rondinella.moneymanageapi.banktransactions.intesa;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDType3Font;
import org.apache.pdfbox.pdmodel.graphics.image.PDImage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;
import org.apache.pdfbox.util.Matrix;
import org.apache.pdfbox.util.Vector;

import java.awt.geom.Point2D;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * A statement PDF as positioned pieces, page by page: runs of text (glyphs on one baseline, split where the gap or a
 * run of spaces is wide, private-use codes decoded) and the amounts drawn as 1-bit images (read with
 * {@link IntesaGlyphs}). Positions are in points from the top left of the page; {@code y} is the middle of the piece.
 */
public final class IntesaPdf {

  /** what kind of statement: plain text, amounts as images, a font of private codes */
  public enum Kind { TEXT, IMAGE_AMOUNTS, PRIVATE_FONT }

  /**
   * A piece of a page. Text: {@code text} decoded. Image: {@code text} as read ({@code ?} for a shape not named).
   */
  public record Item(int page, float y, float x0, float x1, String text, boolean image) {
  }

  public record Pages(Kind kind, int pages, List<Item> items) {
  }

  private record Glyph(int page, float x0, float x1, float baseline, float size, String text) {
  }

  /** images of one line of an amount: pixels high, points high, below the page header */
  private static final int MIN_PX = 20;
  private static final int MAX_PX = 40;
  private static final float MAX_PT = 12;
  private static final float MIN_TOP = 90;

  private IntesaPdf() {
  }

  public static Pages read(byte[] pdf) throws IOException {
    try (PDDocument doc = Loader.loadPDF(pdf)) {
      List<Glyph> glyphs = new ArrayList<>();
      PDFTextStripper stripper = new PDFTextStripper() {
        @Override
        protected void processTextPosition(TextPosition t) {
          String u = t.getUnicode();
          if (u != null && !u.isEmpty()) {
            glyphs.add(new Glyph(getCurrentPageNo() - 1, t.getXDirAdj(), t.getXDirAdj() + t.getWidthDirAdj(),
                t.getYDirAdj(), Math.max(t.getFontSizeInPt(), 4f), u));
          }
        }
      };
      stripper.setSortByPosition(false);
      stripper.getText(doc);

      List<List<Glyph>> lines = lines(glyphs);
      // the letters of a font of private codes, learned from the pieces of text before they are decoded
      List<String> raw = new ArrayList<>();
      for (List<Glyph> line : lines) {
        for (Piece p : pieces(line)) {
          raw.add(p.text());
        }
      }
      Map<Integer, Character> letters = IntesaCodes.learn(raw);
      List<Item> items = new ArrayList<>();
      for (List<Glyph> line : lines) {
        float y = line.getFirst().baseline() - line.getFirst().size() * 0.33f;
        for (Piece p : pieces(line)) {
          items.add(new Item(line.getFirst().page(), y, p.x0(), p.x1(), IntesaCodes.decode(p.text(), letters), false));
        }
      }
      boolean amountImages = false;
      for (int i = 0; i < doc.getNumberOfPages(); i++) {
        List<Item> images = images(doc.getPage(i), i);
        items.addAll(images);
        amountImages |= !images.isEmpty();
      }
      items.sort(Comparator.comparingInt(Item::page).thenComparing(Item::y).thenComparing(Item::x0));
      Kind kind = !letters.isEmpty() ? Kind.PRIVATE_FONT : amountImages ? Kind.IMAGE_AMOUNTS : Kind.TEXT;
      return new Pages(kind, doc.getNumberOfPages(), items);
    }
  }

  /** the glyphs by page and baseline, each line from left to right */
  private static List<List<Glyph>> lines(List<Glyph> glyphs) {
    List<Glyph> sorted = new ArrayList<>(glyphs);
    sorted.sort(Comparator.comparingInt(Glyph::page).thenComparing(Glyph::baseline).thenComparing(Glyph::x0));
    List<List<Glyph>> out = new ArrayList<>();
    List<Glyph> current = null;
    for (Glyph g : sorted) {
      if (current == null || current.getFirst().page() != g.page()
          || Math.abs(g.baseline() - current.getFirst().baseline()) > 2f) {
        current = new ArrayList<>();
        out.add(current);
      }
      current.add(g);
    }
    out.forEach(l -> l.sort(Comparator.comparing(Glyph::x0)));
    return out;
  }

  private record Piece(float x0, float x1, String text) {
  }

  /**
   * The runs of text of a line: a new one where the gap is wider than the font size or after two spaces; a small gap
   * without a space glyph counts as one space. Codes are kept as they are (decoded later).
   */
  private static List<Piece> pieces(List<Glyph> line) {
    List<Piece> out = new ArrayList<>();
    StringBuilder text = new StringBuilder();
    float x0 = 0;
    float x1 = 0;
    int spaces = 0;
    Glyph previous = null;
    for (Glyph g : line) {
      boolean blank = g.text().codePoints().allMatch(IntesaCodes::isSpace);
      if (previous != null) {
        float gap = g.x0() - previous.x1();
        if (gap > previous.size() * 1.2f) {
          spaces = 2;
        } else if (gap > previous.size() * 0.15f && spaces == 0 && !text.isEmpty()) {
          spaces = 1;
        }
      }
      previous = g;
      if (blank) {
        spaces++;
        continue;
      }
      if (spaces >= 2 && !text.isEmpty()) {
        out.add(new Piece(x0, x1, text.toString()));
        text.setLength(0);
      } else if (spaces == 1 && !text.isEmpty()) {
        text.append(' ');
      }
      spaces = 0;
      if (text.isEmpty()) {
        x0 = g.x0();
      }
      text.append(g.text());
      x1 = g.x1();
    }
    if (!text.isEmpty()) {
      out.add(new Piece(x0, x1, text.toString()));
    }
    return out;
  }

  /** the 1-bit images of a page one line high with at least one character of the amount font in them */
  private static List<Item> images(PDPage page, int number) throws IOException {
    List<Item> out = new ArrayList<>();
    float height = page.getCropBox().getUpperRightY();
    float left = page.getCropBox().getLowerLeftX();
    new PDFGraphicsStreamEngine(page) {
      {
        processPage(page);
      }

      @Override
      public void drawImage(PDImage image) throws IOException {
        if (image.getBitsPerComponent() != 1 || image.getHeight() < MIN_PX || image.getHeight() > MAX_PX) {
          return;
        }
        Matrix m = getGraphicsState().getCurrentTransformationMatrix();
        float w = m.getScalingFactorX();
        float h = m.getScalingFactorY();
        float x = m.getTranslateX() - left;
        float top = height - (m.getTranslateY() + h);
        if (h >= MAX_PT || top < MIN_TOP || w <= 0) {
          return;
        }
        String text = IntesaGlyphs.read(IntesaGlyphs.ink(image.getImage()));
        // a label drawn as an image (no character of the amount font in it) is not an amount
        if (text.chars().noneMatch(Character::isDigit)) {
          return;
        }
        out.add(new Item(number, top + h / 2, x, x + w, text, true));
      }

      /** the glyphs of a font drawn with images (the font of private codes) are text, not amounts */
      @Override
      protected void showType3Glyph(Matrix textRenderingMatrix, PDType3Font font, int code, Vector displacement) {
      }

      @Override
      public void appendRectangle(Point2D p0, Point2D p1, Point2D p2, Point2D p3) {
      }

      @Override
      public void clip(int windingRule) {
      }

      @Override
      public void moveTo(float x, float y) {
      }

      @Override
      public void lineTo(float x, float y) {
      }

      @Override
      public void curveTo(float x1, float y1, float x2, float y2, float x3, float y3) {
      }

      @Override
      public Point2D getCurrentPoint() {
        return new Point2D.Float();
      }

      @Override
      public void closePath() {
      }

      @Override
      public void endPath() {
      }

      @Override
      public void strokePath() {
      }

      @Override
      public void fillPath(int windingRule) {
      }

      @Override
      public void fillAndStrokePath(int windingRule) {
      }

      @Override
      public void shadingFill(COSName shadingName) {
      }
    };
    return out;
  }
}
