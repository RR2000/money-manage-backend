package com.rondinella.moneymanageapi.imports;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** One real write of a file import (see {@link ImportLog}). */
@Getter
@Setter
@Entity
@Table(name = "import_log")
public class ImportLogEntry {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  Long id;
  Instant at;
  String kind;
  int files;
  /** one name per line */
  String fileNames;
  String account;
  Integer added;
  Integer matched;
  Integer ambiguous;
  boolean ok;
  String note;
}
