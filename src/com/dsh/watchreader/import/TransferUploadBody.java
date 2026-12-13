package com.dsh.watchreader.imports;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;

/**
 * Bounded copy of an upload body from a socket to a temporary file.
 *
 * This is the first incremental extraction from TransferServer: request framing,
 * chunk parsing and byte limits live here, while routing, locks, callbacks and
 * publication stay in the server. Keeping the parser independent makes the
 * security rules testable without opening a listening socket.
 */
final class TransferUploadBody {
    private static final int MAX_CHUNKS = 1_000_000;
    private static final int MAX_TRAILERS = 16;

    static final class Result {
        final long total;
        final boolean overflow;
        final boolean chunked;

        Result(long total, boolean overflow, boolean chunked) {
            this.total = total;
            this.overflow = overflow;
            this.chunked = chunked;
        }
    }

    static final class BadChunkException extends IOException {
        BadChunkException(String message) { super(message); }
    }

    static final class IncompleteBodyException extends IOException {
        IncompleteBodyException() { super("incomplete body"); }
    }

    static final class AbortedException extends IOException {
        AbortedException() { super("upload aborted"); }
    }

    interface Sink {
        /** Called before every read; throw {@link AbortedException} when the Session stops. */
        void checkAbort() throws IOException;

        /** Called after bytes were written. The server may throttle UI callbacks here. */
        void onProgress(long total, long declared, boolean chunked) throws IOException;
    }

    private TransferUploadBody() {
    }

    static Result copy(
            TransferHttpCodec.Request request,
            InputStream in,
            OutputStream out,
            long maxBytes,
            long deadline,
            Sink sink) throws IOException {
        boolean chunked = "chunked".equalsIgnoreCase(request.headers.get("transfer-encoding"));
        long declared = -1;
        String lengthHeader = request.headers.get("content-length");
        if (lengthHeader != null) {
            try {
                declared = Long.parseLong(lengthHeader.trim());
            } catch (NumberFormatException error) {
                throw new BadChunkException("bad content length");
            }
        }
        long total = 0;
        byte[] buffer = new byte[32768];
        if (chunked) {
            int chunks = 0;
            while (true) {
                checkDeadline(deadline);
                sink.checkAbort();
                if (++chunks > MAX_CHUNKS) throw new BadChunkException("too many chunks");
                String line = TransferHttpCodec.readLine(in);
                if (line == null) throw new BadChunkException("chunk size missing");
                int semi = line.indexOf(';');
                String hex = (semi >= 0 ? line.substring(0, semi) : line).trim();
                long chunkSize;
                try {
                    chunkSize = Long.parseLong(hex, 16);
                } catch (NumberFormatException error) {
                    throw new BadChunkException("bad chunk size");
                }
                if (chunkSize == 0) {
                    readTrailers(in, deadline);
                    return new Result(total, false, true);
                }
                if (chunkSize < 0) throw new BadChunkException("negative chunk size");
                if (chunkSize > maxBytes - total) {
                    return new Result(total, true, true);
                }
                long left = chunkSize;
                while (left > 0) {
                    checkDeadline(deadline);
                    sink.checkAbort();
                    int count = in.read(buffer, 0, (int) Math.min(buffer.length, left));
                    if (count < 0) throw new BadChunkException("unexpected eof");
                    if (count > maxBytes - total) {
                        return new Result(total, true, true);
                    }
                    out.write(buffer, 0, count);
                    total += count;
                    left -= count;
                    sink.onProgress(total, declared, true);
                }
                String delimiter = TransferHttpCodec.readLine(in);
                if (delimiter == null || !delimiter.isEmpty()) {
                    throw new BadChunkException("bad chunk delimiter");
                }
            }
        }

        long left = declared;
        while (left > 0) {
            checkDeadline(deadline);
            sink.checkAbort();
            int count = in.read(buffer, 0, (int) Math.min(buffer.length, left));
            if (count < 0) break;
            if (count > maxBytes - total) {
                return new Result(total, true, false);
            }
            out.write(buffer, 0, count);
            total += count;
            left -= count;
            sink.onProgress(total, declared, false);
        }
        if (total < declared) throw new IncompleteBodyException();
        return new Result(total, false, false);
    }

    private static void readTrailers(InputStream in, long deadline) throws IOException {
        int trailers = 0;
        while (true) {
            checkDeadline(deadline);
            String trailer = TransferHttpCodec.readLine(in);
            if (trailer == null || trailer.isEmpty()) return;
            if (++trailers > MAX_TRAILERS) throw new BadChunkException("too many trailers");
        }
    }

    private static void checkDeadline(long deadline) throws SocketTimeoutException {
        if (System.nanoTime() > deadline) throw new SocketTimeoutException("request deadline exceeded");
    }
}
