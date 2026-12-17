package com.aisep.documents.infrastructure;

/** Checks on images produced by render runs before they are kept. */
public final class ImageChecks {

    private ImageChecks() {}

    /** Throws when the bytes are not a PNG of plausible size; the header is read, the image is not decoded. */
    public static void requirePng(byte[] png) {
        Texts.pngSize(png);
    }
}
