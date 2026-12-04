package com.rondinella.moneymanageapi.stocks;

import com.rondinella.moneymanageapi.imports.FileSample;
import com.rondinella.moneymanageapi.imports.ImportDetector;
import com.rondinella.moneymanageapi.imports.ImportKind;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * A CSV of prices: two columns, a date and a price on every line as {@link Instruments#priceLine} reads them (a header
 * line allowed). Only ever a weak match: whose prices they are (the ISIN) the user always chooses.
 */
@Component
public class PricesDetector implements ImportDetector {

  static final int HEAD_LINES = 20;

  @Override
  public ImportKind kind() {
    return ImportKind.PRICES;
  }

  @Override
  public int detect(FileSample file) {
    List<String> lines = file.head(HEAD_LINES);
    int prices = 0;
    for (int i = 0; i < lines.size(); i++) {
      boolean price = Instruments.priceCells(lines.get(i)).length == 2 && Instruments.priceLine(lines.get(i)) != null;
      if (price) {
        prices++;
      } else if (i > 0) {
        return NONE;
      }
    }
    return prices > 0 ? WEAK : NONE;
  }
}
