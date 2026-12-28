package com.h3mod.patcher;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;

/** Rewrites a zip by copying entries' compressed bytes as they are (no recompression), dropping or
 *  replacing some and adding new ones. Stored entries are aligned to 4 bytes (zipalign). No zip64. */
final class RawZip {
    static final class Entry {
        String name; int flags, method, time, crc; long csize, usize, localOffset;
        long dataOffset = -1;
    }

    final RandomAccessFile file;
    final List<Entry> entries = new ArrayList<>();

    RawZip(File f) throws IOException {
        file = new RandomAccessFile(f, "r");
        long len = file.length();
        int tail = (int) Math.min(len, 65557);
        byte[] t = new byte[tail];
        file.seek(len - tail); file.readFully(t);
        ByteBuffer b = ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN);
        int eocd = -1;
        for (int i = tail - 22; i >= 0; i--) if (b.getInt(i) == 0x06054b50) { eocd = i; break; }
        if (eocd < 0) throw new IOException("not a zip");
        int n = b.getShort(eocd + 10) & 0xffff;
        long cdSize = b.getInt(eocd + 12) & 0xffffffffL, cdOff = b.getInt(eocd + 16) & 0xffffffffL;
        byte[] cd = new byte[(int) cdSize];
        file.seek(cdOff); file.readFully(cd);
        ByteBuffer c = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN);
        int p = 0;
        for (int i = 0; i < n; i++) {
            if (c.getInt(p) != 0x02014b50) throw new IOException("bad central directory");
            Entry e = new Entry();
            e.flags = c.getShort(p + 8) & 0xffff; e.method = c.getShort(p + 10) & 0xffff;
            e.time = c.getInt(p + 12); e.crc = c.getInt(p + 16);
            e.csize = c.getInt(p + 20) & 0xffffffffL; e.usize = c.getInt(p + 24) & 0xffffffffL;
            int nl = c.getShort(p + 28) & 0xffff, xl = c.getShort(p + 30) & 0xffff, cl = c.getShort(p + 32) & 0xffff;
            e.localOffset = c.getInt(p + 42) & 0xffffffffL;
            e.name = new String(cd, p + 46, nl, StandardCharsets.UTF_8);
            entries.add(e);
            p += 46 + nl + xl + cl;
        }
    }

    Entry find(String name) { for (Entry e : entries) if (e.name.equals(name)) return e; return null; }

    long dataOffset(Entry e) throws IOException {
        if (e.dataOffset < 0) {
            byte[] h = new byte[30];
            file.seek(e.localOffset); file.readFully(h);
            ByteBuffer b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN);
            if (b.getInt(0) != 0x04034b50) throw new IOException("bad local header: " + e.name);
            e.dataOffset = e.localOffset + 30 + (b.getShort(26) & 0xffff) + (b.getShort(28) & 0xffff);
        }
        return e.dataOffset;
    }

    /** The entry's uncompressed bytes (for small entries such as the manifest). */
    byte[] read(Entry e) throws IOException {
        byte[] c = new byte[(int) e.csize];
        file.seek(dataOffset(e)); file.readFully(c);
        if (e.method == 0) return c;
        Inflater inf = new Inflater(true);
        inf.setInput(c);
        byte[] out = new byte[(int) e.usize];
        try { int got = 0; while (got < out.length && !inf.finished()) { int r = inf.inflate(out, got, out.length - got); if (r == 0 && inf.needsInput()) break; got += r; } }
        catch (DataFormatException x) { throw new IOException(x); }
        finally { inf.end(); }
        return out;
    }

    void close() { try { file.close(); } catch (IOException ignored) { } }

    // ------------------------------------------------------------------ writer
    static final class Writer implements Closeable {
        final OutputStream out; long pos;
        final ByteArrayOutputStream cd = new ByteArrayOutputStream(); int count;
        Writer(File f) throws IOException { out = new BufferedOutputStream(new FileOutputStream(f), 1 << 20); }

        private void header(String name, int flags, int method, int time, int crc, long csize, long usize) throws IOException {
            byte[] nb = name.getBytes(StandardCharsets.UTF_8);
            int pad = 0;
            if (method == 0) { long dataAt = pos + 30 + nb.length; pad = (int) ((4 - dataAt % 4) % 4); }
            ByteBuffer h = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
            h.putInt(0x04034b50).putShort((short) 20).putShort((short) (flags & 0x0800)).putShort((short) method)
             .putInt(time).putInt(crc).putInt((int) csize).putInt((int) usize).putShort((short) nb.length).putShort((short) pad);
            long local = pos;
            write(h.array()); write(nb); if (pad > 0) write(new byte[pad]);
            ByteBuffer c = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN);
            c.putInt(0x02014b50).putShort((short) 20).putShort((short) 20).putShort((short) (flags & 0x0800)).putShort((short) method)
             .putInt(time).putInt(crc).putInt((int) csize).putInt((int) usize).putShort((short) nb.length)
             .putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 0).putInt(0).putInt((int) local);
            cd.write(c.array()); cd.write(nb); count++;
        }
        private void write(byte[] b) throws IOException { out.write(b); pos += b.length; }

        /** Copy an entry of another zip byte for byte. */
        void copy(RawZip from, Entry e) throws IOException {
            header(e.name, e.flags, e.method, e.time, e.crc, e.csize, e.usize);
            from.file.seek(from.dataOffset(e));
            byte[] buf = new byte[1 << 16]; long left = e.csize;
            while (left > 0) { int r = from.file.read(buf, 0, (int) Math.min(buf.length, left)); if (r < 0) throw new EOFException(); out.write(buf, 0, r); left -= r; pos += r; }
        }
        /** Add bytes, deflated. */
        void deflated(String name, byte[] data) throws IOException {
            CRC32 crc = new CRC32(); crc.update(data);
            Deflater d = new Deflater(9, true); d.setInput(data); d.finish();
            ByteArrayOutputStream c = new ByteArrayOutputStream(); byte[] buf = new byte[1 << 16];
            while (!d.finished()) { int r = d.deflate(buf); c.write(buf, 0, r); }
            d.end();
            byte[] cb = c.toByteArray();
            header(name, 0, 8, DOS_TIME, (int) crc.getValue(), cb.length, data.length);
            write(cb);
        }
        /** Add a file uncompressed (aligned to 4 bytes). */
        void stored(String name, File f) throws IOException {
            CRC32 crc = new CRC32(); byte[] buf = new byte[1 << 16];
            try (InputStream in = new FileInputStream(f)) { int r; while ((r = in.read(buf)) > 0) crc.update(buf, 0, r); }
            header(name, 0, 0, DOS_TIME, (int) crc.getValue(), f.length(), f.length());
            try (InputStream in = new FileInputStream(f)) { int r; while ((r = in.read(buf)) > 0) { out.write(buf, 0, r); pos += r; } }
        }
        @Override public void close() throws IOException {
            long cdAt = pos; byte[] c = cd.toByteArray(); write(c);
            ByteBuffer e = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
            e.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) count).putShort((short) count)
             .putInt(c.length).putInt((int) cdAt).putShort((short) 0);
            write(e.array());
            out.close();
        }
    }
    static final int DOS_TIME = (2026 - 1980) << 25 | 1 << 21 | 1 << 16;   // 2026-01-01
}
