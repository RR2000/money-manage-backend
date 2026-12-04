package com.rondinella.moneymanageapi.imports;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * One upload page for every import: the kinds of file and their endpoints, what the files sent are (by their content,
 * nothing written) and the history of the imports.
 */
@RestController
@RequestMapping(path = "/api/imports", produces = "application/json")
public class ImportDetectController {

  private final ImportDetection detection;
  private final ImportLog log;

  public ImportDetectController(ImportDetection detection, ImportLog log) {
    this.detection = detection;
    this.log = log;
  }

  /** the kinds of file, in menu order */
  @GetMapping("/kinds")
  public List<ImportKind.View> kinds() {
    return detection.kinds();
  }

  /** what each file is and where it goes (at most 60 files, 20 MB): read only */
  @PostMapping(value = "/detect", consumes = "multipart/form-data")
  public ImportDetection.Result detect(@RequestParam("files") List<MultipartFile> files) {
    return detection.detect(files);
  }

  /** the latest imports, newest first */
  @GetMapping("/recent")
  public List<ImportLog.Entry> recent(@RequestParam(defaultValue = "20") int limit) {
    return log.recent(limit);
  }
}
