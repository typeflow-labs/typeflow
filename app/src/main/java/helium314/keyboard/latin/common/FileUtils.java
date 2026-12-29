/*
 * Copyright (C) 2013 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.common;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;

import helium314.keyboard.latin.utils.ExecutorUtils;

/**
 * A simple class to help with removing directories recursively.
 */
public class FileUtils {

    public static boolean deleteRecursively(final File path) {
        if (path.isDirectory()) {
            final File[] files = path.listFiles();
            if (files != null) {
                for (final File child : files) {
                    deleteRecursively(child);
                }
            }
        }
        return path.delete();
    }

    /**
     *  copy data to file on different thread to avoid NetworkOnMainThreadException
     *  still effectively blocking, as we only use small files which are mostly stored locally
     */
    public static void copyContentUriToNewFile(final Uri uri, final Context context, final File outfile) throws IOException {
        copyContentUriToNewFileWithMaxBytes(uri, context, outfile, Long.MAX_VALUE);
    }

    public static void copyContentUriToNewFileWithMaxBytes(final Uri uri, final Context context, final File outfile, final long maxBytes) throws IOException {
        final boolean[] allOk = new boolean[] { true };
        final CountDownLatch wait = new CountDownLatch(1);
        ExecutorUtils.getBackgroundExecutor(ExecutorUtils.KEYBOARD).execute(() -> {
            try (InputStream stream = context.getContentResolver().openInputStream(uri)) {
                if (stream == null) {
                    allOk[0] = false;
                } else {
                    copyStreamToNewFileWithLimit(stream, outfile, maxBytes);
                }
            } catch (Throwable e) {
                allOk[0] = false;
                outfile.delete();
            } finally {
                wait.countDown();
            }
        });
        try {
            wait.await();
        } catch (InterruptedException e) {
            allOk[0] = false;
        }
        if (!allOk[0] || !outfile.exists() || outfile.length() <= 0L) {
            outfile.delete();
            throw new IOException("could not copy from uri");
        }
    }

    public static void copyStreamToNewFile(final InputStream in, final File outfile) throws IOException {
        if (in == null) {
            throw new IOException("null input stream");
        }
        try (InputStream stream = in) {
            copyStreamToNewFileWithLimit(stream, outfile, Long.MAX_VALUE);
        }
    }

    private static void copyStreamToNewFileWithLimit(final InputStream in, final File outfile, final long maxBytes) throws IOException {
        File parentFile = outfile.getParentFile();
        if (parentFile == null || (!parentFile.exists() && !parentFile.mkdirs())) {
            throw new IOException("could not create parent folder");
        }
        try (FileOutputStream out = new FileOutputStream(outfile)) {
            byte[] buf = new byte[8192];
            long total = 0L;
            int len;
            while ((len = in.read(buf)) > 0) {
                total += len;
                if (total > maxBytes) {
                    throw new IOException("exceeded max clipboard file size");
                }
                out.write(buf, 0, len);
            }
            out.flush();
        }
    }

    public static void copyStreamToOtherStream(final InputStream in, final OutputStream out) throws IOException {
        byte[] buf = new byte[4096];
        int len;
        while ((len = in.read(buf)) > 0) {
            out.write(buf, 0, len);
        }
        out.flush();
    }

}
