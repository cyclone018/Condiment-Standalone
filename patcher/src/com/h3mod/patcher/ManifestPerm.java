package com.h3mod.patcher;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Adds &lt;uses-permission android:name="PERM"/&gt; to a binary AndroidManifest.xml (AXML) by copying an
 *  existing uses-permission element and pointing the copy at a new string (port of manifest_perm.py). */
final class ManifestPerm {
    static byte[] add(byte[] axml, String... perms) {
        ByteBuffer b = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        if ((b.getShort(0) & 0xffff) != 0x0003) throw new IllegalArgumentException("not AXML");
        int po = 8;
        if ((b.getShort(po) & 0xffff) != 0x0001) throw new IllegalArgumentException("string pool expected");
        int hsz = b.getShort(po + 2) & 0xffff, psize = b.getInt(po + 4);
        int count = b.getInt(po + 8), styles = b.getInt(po + 12), flags = b.getInt(po + 16), sstart = b.getInt(po + 20);
        if (styles != 0) throw new IllegalArgumentException("styled strings not handled");
        boolean utf8 = (flags & 0x100) != 0;
        List<String> strs = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int p = po + sstart + b.getInt(po + hsz + 4 * i);
            if (utf8) {
                int n = axml[p] & 0xff; p += (n & 0x80) != 0 ? 2 : 1;
                n = axml[p] & 0xff;
                if ((n & 0x80) != 0) { n = ((n & 0x7f) << 8) | (axml[p + 1] & 0xff); p += 2; } else p += 1;
                strs.add(new String(axml, p, n, StandardCharsets.UTF_8));
            } else {
                int n = b.getShort(p) & 0xffff; p += 2;
                if ((n & 0x8000) != 0) { n = ((n & 0x7fff) << 16) | (b.getShort(p) & 0xffff); p += 2; }
                strs.add(new String(axml, p, 2 * n, StandardCharsets.UTF_16LE));
            }
        }
        byte[] rest = Arrays.copyOfRange(axml, po + psize, axml.length);
        ByteBuffer r = ByteBuffer.wrap(rest).order(ByteOrder.LITTLE_ENDIAN);
        int iUp = strs.indexOf("uses-permission");
        if (iUp < 0) throw new IllegalArgumentException("no uses-permission");
        int so = -1, ssz = 0, eo = -1, esz = 0;
        for (int o = 0; o < rest.length; ) {
            int typ = r.getShort(o) & 0xffff, size = r.getInt(o + 4);
            if (typ == 0x0102 && r.getInt(o + 20) == iUp && so < 0) { so = o; ssz = size; }
            if (typ == 0x0103 && r.getInt(o + 20) == iUp && so >= 0 && eo < 0) { eo = o; esz = size; }
            o += size;
        }
        if (so < 0 || eo < 0) throw new IllegalArgumentException("no uses-permission element");
        int attrStart = r.getShort(so + 24) & 0xffff, attrCount = r.getShort(so + 28) & 0xffff;
        if (attrCount != 1) throw new IllegalArgumentException("uses-permission with extra attributes");
        int ao = 16 + attrStart;   // attribute offset inside the element
        ByteArrayOutputStream insert = new ByteArrayOutputStream();
        int added = 0;
        for (String perm : perms) {
            if (strs.contains(perm)) continue;
            int idx = strs.size(); strs.add(perm);
            byte[] el = Arrays.copyOfRange(rest, so, so + ssz);
            ByteBuffer e = ByteBuffer.wrap(el).order(ByteOrder.LITTLE_ENDIAN);
            e.putInt(ao + 8, idx); e.putInt(ao + 16, idx);
            insert.write(el, 0, el.length); insert.write(rest, eo, esz);
            added++;
        }
        if (added == 0) return axml;
        byte[] ins = insert.toByteArray();
        byte[] pool = buildPool(flags, utf8, strs);
        int total = 8 + pool.length + rest.length + ins.length;
        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.putShort((short) 0x0003).putShort((short) 8).putInt(total);
        out.put(pool);
        out.put(rest, 0, eo + esz); out.put(ins); out.put(rest, eo + esz, rest.length - eo - esz);
        return out.array();
    }

    static byte[] buildPool(int flags, boolean utf8, List<String> strs) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        int[] offs = new int[strs.size()];
        for (int i = 0; i < strs.size(); i++) {
            String s = strs.get(i); offs[i] = body.size();
            if (utf8) {
                byte[] e = s.getBytes(StandardCharsets.UTF_8); int n16 = s.length();
                for (int n : new int[] { n16, e.length }) {
                    if (n < 0x80) body.write(n); else { body.write(0x80 | (n >> 8)); body.write(n & 0xff); }
                }
                body.write(e, 0, e.length); body.write(0);
            } else {
                byte[] e = s.getBytes(StandardCharsets.UTF_16LE); int n = e.length / 2;
                if (n < 0x8000) { body.write(n & 0xff); body.write(n >> 8); }
                else { int hi = 0x8000 | (n >> 16), lo = n & 0xffff; body.write(hi & 0xff); body.write(hi >> 8); body.write(lo & 0xff); body.write(lo >> 8); }
                body.write(e, 0, e.length); body.write(0); body.write(0);
            }
        }
        while (body.size() % 4 != 0) body.write(0);
        byte[] bb = body.toByteArray();
        int hsz = 28, sstart = hsz + 4 * strs.size(), size = sstart + bb.length;
        ByteBuffer p = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        p.putShort((short) 0x0001).putShort((short) hsz).putInt(size).putInt(strs.size()).putInt(0).putInt(flags).putInt(sstart).putInt(0);
        for (int o : offs) p.putInt(o);
        p.put(bb);
        return p.array();
    }
}
