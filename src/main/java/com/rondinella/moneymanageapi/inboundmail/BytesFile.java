package com.rondinella.moneymanageapi.inboundmail;

import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** An attachment as the importers take an uploaded file, so that the mail goes through the same code as an upload. */
record BytesFile(String name, String contentType, byte[] bytes) implements MultipartFile {

  @Override
  public String getName() {
    return "file";
  }

  @Override
  public String getOriginalFilename() {
    return name;
  }

  @Override
  public String getContentType() {
    return contentType;
  }

  @Override
  public boolean isEmpty() {
    return bytes.length == 0;
  }

  @Override
  public long getSize() {
    return bytes.length;
  }

  @Override
  public byte[] getBytes() {
    return bytes;
  }

  @Override
  public InputStream getInputStream() {
    return new ByteArrayInputStream(bytes);
  }

  @Override
  public void transferTo(File dest) throws IOException {
    throw new IOException("not supported");
  }

  @Override
  public String toString() {
    return "BytesFile[size=" + bytes.length + "]";
  }
}
