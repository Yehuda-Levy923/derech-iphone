package com.derech.app;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.concurrent.ArrayBlockingQueue;

/** Reads a stream on a second thread so that decompression and parsing overlap. */
final class ReadAheadStream extends InputStream {
    private final InputStream source;
    private final ArrayBlockingQueue<Block> filled = new ArrayBlockingQueue<>(4);
    private final ArrayBlockingQueue<Block> empty = new ArrayBlockingQueue<>(5);
    private final Thread worker;
    private volatile boolean closed;
    private Block current;
    private int position;

    private static final class Block {
        byte[] data = new byte[1 << 18];
        int length;
        IOException ioError;
        RuntimeException runtimeError;
    }

    ReadAheadStream(InputStream source) {
        this.source = source;
        for (int i = 0; i < 4; i++) {
            empty.add(new Block());
        }
        worker = new Thread("unpack") {
            @Override
            public void run() {
                unpack();
            }
        };
        worker.setDaemon(true);
        worker.start();
    }

    private void unpack() {
        try {
            while (!closed) {
                Block block = empty.take();
                block.length = 0;
                try {
                    int read;
                    while (block.length < block.data.length
                            && (read = source.read(block.data, block.length, block.data.length - block.length)) > 0) {
                        block.length += read;
                    }
                } catch (IOException e) {
                    block.ioError = e;
                } catch (RuntimeException e) {
                    block.runtimeError = e;
                }
                boolean last = block.ioError != null || block.runtimeError != null || block.length == 0;
                filled.put(block);
                if (last) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            // Closed.
        }
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        while (current == null || position == current.length) {
            if (current != null && (current.length == 0 || current.ioError != null || current.runtimeError != null)) {
                if (current.ioError != null) {
                    throw current.ioError;
                }
                if (current.runtimeError != null) {
                    throw current.runtimeError;
                }
                return -1;
            }
            try {
                if (current != null) {
                    empty.put(current);
                }
                current = filled.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }
            position = 0;
        }
        int count = Math.min(length, current.length - position);
        System.arraycopy(current.data, position, target, offset, count);
        position += count;
        return count;
    }

    @Override
    public int read() throws IOException {
        byte[] one = new byte[1];
        int count = read(one, 0, 1);
        return count < 0 ? -1 : one[0] & 255;
    }

    @Override
    public void close() throws IOException {
        closed = true;
        worker.interrupt();
        boolean interrupted = false;
        while (true) {
            try {
                worker.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        source.close();
    }
}
