package com.supertext.sdk.v2;

import java.util.Arrays;
import java.util.Objects;

/** A downloaded document. */
public final class DownloadedFile {
    private final byte[] content;
    private final String fileName;

    /**
     * Creates the value.
     *
     * @param content the document
     * @param fileName from {@code Content-Disposition}, when present
     */
    public DownloadedFile(byte[] content, String fileName) {
        this.content = content == null ? new byte[0] : content.clone();
        this.fileName = fileName;
    }

    /** @return the document */
    public byte[] getContent() {
        return content.clone();
    }

    /** @return from {@code Content-Disposition}, when present */
    public String getFileName() {
        return fileName;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DownloadedFile)) {
            return false;
        }
        DownloadedFile other = (DownloadedFile) o;
        return Arrays.equals(content, other.content)
                && Objects.equals(fileName, other.fileName);
    }

    @Override
    public int hashCode() {
        return Objects.hash(Arrays.hashCode(content), fileName);
    }

    @Override
    public String toString() {
        return "DownloadedFile{" + "content=" + content.length + " bytes" + ", " + "fileName=" + fileName + "}";
    }
}
