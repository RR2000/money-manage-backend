package com.rondinella.moneymanageapi.inboundmail;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Import by e-mail. {@code POST /api/inbound-mail} is for the mail Worker only (no login: its HMAC signature is the
 * credential); the rest is for the logged-in user the feature is on for (404 for everybody else).
 */
@RestController
@RequestMapping(path = "/api/inbound-mail", produces = "application/json")
public class InboundMailController {

  private final InboundMail inbound;
  private final MailImports imports;

  public InboundMailController(InboundMail inbound, MailImports imports) {
    this.inbound = inbound;
    this.imports = imports;
  }

  /** a mail from the Worker (see InboundMessage); the answer is only a code */
  @PostMapping(consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  public ResponseEntity<Map<String, String>> receive(HttpServletRequest request) throws IOException {
    byte[] body = read(request);
    InboundMail.Answer a = body == null ? new InboundMail.Answer(org.springframework.http.HttpStatus.CONTENT_TOO_LARGE,
        "TOO_LARGE") : inbound.receive(body, request.getHeader(MailSignature.TIMESTAMP_HEADER),
        request.getHeader(MailSignature.SIGNATURE_HEADER));
    return ResponseEntity.status(a.status()).body(Map.of("result", a.result()));
  }

  /** the body, at most {@link InboundMessage#MAX_BODY} bytes; null when longer */
  private static byte[] read(HttpServletRequest request) throws IOException {
    long declared = request.getContentLengthLong();
    if (declared > InboundMessage.MAX_BODY) {
      return null;
    }
    try (InputStream in = request.getInputStream()) {
      byte[] bytes = in.readNBytes((int) InboundMessage.MAX_BODY + 1);
      return bytes.length > InboundMessage.MAX_BODY ? null : bytes;
    }
  }

  @GetMapping("/settings")
  public MailImports.SettingsView settings() {
    return imports.settings();
  }

  @PutMapping(value = "/settings", consumes = MediaType.APPLICATION_JSON_VALUE)
  public MailImports.SettingsView update(@RequestBody MailImports.SettingsUpdate body) {
    return imports.update(body);
  }

  /** the mails whose files wait on /import, newest first */
  @GetMapping("/imports")
  public List<MailImports.MailView> pending() {
    return imports.pending();
  }

  /** a file still waiting, to be imported by the page like an upload */
  @GetMapping(value = "/imports/{mailId:\\d+}/files/{fileId:\\d+}", produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
  public ResponseEntity<byte[]> file(@PathVariable long mailId, @PathVariable long fileId) {
    Map.Entry<String, byte[]> f = imports.file(mailId, fileId);
    return ResponseEntity.ok()
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.getKey(),
            StandardCharsets.UTF_8).build().toString())
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .contentType(MediaType.APPLICATION_OCTET_STREAM)
        .body(f.getValue());
  }

  /** the page wrote the file with the endpoint of its kind: its bytes are deleted */
  @PostMapping(value = "/imports/{mailId:\\d+}/files/{fileId:\\d+}/imported")
  public ResponseEntity<Void> imported(@PathVariable long mailId, @PathVariable long fileId,
                                       @RequestBody(required = false) MailImports.Imported body) {
    imports.imported(mailId, fileId, body);
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/imports/{mailId:\\d+}/files/{fileId:\\d+}/discard")
  public ResponseEntity<Void> discard(@PathVariable long mailId, @PathVariable long fileId) {
    imports.discard(mailId, fileId);
    return ResponseEntity.noContent().build();
  }

  /** every file still waiting of the mail discarded */
  @DeleteMapping("/imports/{mailId:\\d+}")
  public ResponseEntity<Void> discardAll(@PathVariable long mailId) {
    imports.discardAll(mailId);
    return ResponseEntity.noContent().build();
  }
}
