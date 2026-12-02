package com.rondinella.moneymanageapi.banktransactions.intesa;

import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * The amounts some Intesa statements draw as 1-bit images (2024Q4, 2025Q1): one small fixed font, 13 shapes (0-9 , . +)
 * named once in {@code intesa/amount-glyphs.txt}. An image is cut into its characters (runs of columns with ink, each
 * cropped to its rows of ink) and every character is looked up by its exact shape and height in the image. A shape
 * that is not named is never guessed: it reads as {@code ?}.
 */
public final class IntesaGlyphs {

  public static final char UNKNOWN = '?';
  private static final Map<String, Character> SHAPES = load();

  private IntesaGlyphs() {
  }

  private static Map<String, Character> load() {
    Map<String, Character> out = new HashMap<>();
    try (InputStream in = IntesaGlyphs.class.getResourceAsStream("/intesa/amount-glyphs.txt")) {
      if (in == null) {
        throw new IllegalStateException("intesa/amount-glyphs.txt missing");
      }
      BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.US_ASCII));
      String line;
      while ((line = r.readLine()) != null) {
        if (line.isBlank() || line.startsWith("#")) {
          continue;
        }
        out.put(line.substring(2).strip(), line.charAt(0));
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return Collections.unmodifiableMap(out);
  }

  /** the named shapes: key (see {@link #key}) to character */
  public static Map<String, Character> shapes() {
    return SHAPES;
  }

  /** the ink of an image: true where it is drawn; the ink is the minority colour (a stencil can come either way) */
  public static boolean[][] ink(BufferedImage image) {
    int w = image.getWidth();
    int h = image.getHeight();
    boolean[][] light = new boolean[h][w];
    long count = 0;
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        int argb = image.getRGB(x, y);
        int lum = (((argb >> 16) & 255) * 299 + ((argb >> 8) & 255) * 587 + (argb & 255) * 114) / 1000;
        boolean l = (argb >>> 24) == 0 || lum > 128;
        light[y][x] = l;
        if (l) {
          count++;
        }
      }
    }
    if (count * 2 >= (long) w * h) {
      for (boolean[] row : light) {
        for (int x = 0; x < w; x++) {
          row[x] = !row[x];
        }
      }
    }
    return light;
  }

  /** the text of an image: one character per run of columns with ink, {@link #UNKNOWN} for a shape not named */
  public static String read(boolean[][] ink) {
    int h = ink.length;
    int w = h == 0 ? 0 : ink[0].length;
    StringBuilder text = new StringBuilder();
    int x = 0;
    while (x < w) {
      if (!column(ink, x)) {
        x++;
        continue;
      }
      int start = x;
      while (x < w && column(ink, x)) {
        x++;
      }
      Character c = SHAPES.get(key(ink, start, x));
      text.append(c == null ? UNKNOWN : c);
    }
    return text.toString();
  }

  private static boolean column(boolean[][] ink, int x) {
    for (boolean[] row : ink) {
      if (row[x]) {
        return true;
      }
    }
    return false;
  }

  /** "rows x columns @ first row : ink row by row" of the columns [from, to) cropped to their rows of ink */
  static String key(boolean[][] ink, int from, int to) {
    int top = -1;
    int bottom = -1;
    for (int y = 0; y < ink.length; y++) {
      for (int x = from; x < to; x++) {
        if (ink[y][x]) {
          if (top < 0) {
            top = y;
          }
          bottom = y;
          break;
        }
      }
    }
    StringBuilder k = new StringBuilder().append(bottom - top + 1).append('x').append(to - from).append('@').append(top)
        .append(':');
    for (int y = top; y <= bottom; y++) {
      for (int x = from; x < to; x++) {
        k.append(ink[y][x] ? '1' : '0');
      }
    }
    return k.toString();
  }
}
