package com.rondinella.moneymanageapi.salary;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * The salary: payslips and yearly tax certificates (PDF) imported (a dry run by default), the months with their bank
 * credit and the years checked against the certificate, a payslip's lines, and a pension fund's estimate rebuilt from
 * the TFR the payslips paid in (a dry run by default).
 */
@RestController
@RequestMapping(path = "/api/salary", produces = "application/json")
public class SalaryController {

  private final Salary salary;

  public SalaryController(Salary salary) {
    this.salary = salary;
  }

  @GetMapping
  public Salary.Overview overview() {
    return salary.overview();
  }

  @PostMapping(value = "/import", consumes = "multipart/form-data")
  public Salary.ImportResult importFiles(@RequestParam("files") List<MultipartFile> files,
                                         @RequestParam(defaultValue = "true") boolean dryRun) {
    return salary.importFiles(files, dryRun);
  }

  @GetMapping("/payslips/{id:[0-9]+}/lines")
  public List<Salary.LineView> lines(@PathVariable long id) {
    return salary.lines(id);
  }

  @DeleteMapping("/payslips/{id:[0-9]+}")
  public ResponseEntity<Void> deletePayslip(@PathVariable long id) {
    salary.deletePayslip(id);
    return ResponseEntity.noContent().build();
  }

  @DeleteMapping("/certificates/{id:[0-9]+}")
  public ResponseEntity<Void> deleteCertificate(@PathVariable long id) {
    salary.deleteCertificate(id);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/pension-estimate/{fundId:[0-9]+}")
  public Salary.Estimate pensionEstimate(@PathVariable long fundId, @RequestParam(defaultValue = "true") boolean dryRun) {
    return salary.pensionEstimate(fundId, dryRun);
  }
}
