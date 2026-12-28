#!/usr/bin/env python3
"""Add <uses-permission android:name="PERM"/> to a binary AndroidManifest.xml (AXML),
right after an existing uses-permission, by copying it and pointing the copy at a new string.
usage: manifest_perm.py in.xml out.xml android.permission.RECORD_AUDIO [more...]"""
import struct, sys

def u16(b, o): return struct.unpack_from("<H", b, o)[0]
def u32(b, o): return struct.unpack_from("<I", b, o)[0]

def read_pool(b, o):
    typ, hsz, size = struct.unpack_from("<HHI", b, o)
    assert typ == 0x0001, "string pool expected"
    count, styles, flags, sstart, stystart = struct.unpack_from("<IIIII", b, o + 8)
    assert styles == 0, "styled strings not handled"
    utf8 = bool(flags & 0x100)
    offs = [u32(b, o + hsz + 4 * i) for i in range(count)]
    data = b[o + sstart: o + size]
    strs = []
    for off in offs:
        p = off
        if utf8:
            n = data[p]; p += 2 if n & 0x80 else 1     # utf16 length
            n = data[p];
            if n & 0x80: n = ((n & 0x7f) << 8) | data[p + 1]; p += 2
            else: p += 1
            strs.append(data[p:p + n].decode("utf-8"))
        else:
            n = u16(data, p); p += 2
            if n & 0x8000: n = ((n & 0x7fff) << 16) | u16(data, p); p += 2
            strs.append(data[p:p + 2 * n].decode("utf-16-le"))
    return size, flags, utf8, strs

def build_pool(flags, utf8, strs):
    body = bytearray(); offs = []
    for s in strs:
        offs.append(len(body))
        if utf8:
            e = s.encode("utf-8"); n16 = len(s.encode("utf-16-le")) // 2
            for n in (n16, len(e)):
                body += bytes([n]) if n < 0x80 else bytes([0x80 | (n >> 8), n & 0xff])
            body += e + b"\0"
        else:
            e = s.encode("utf-16-le"); n = len(e) // 2
            body += struct.pack("<H", n) if n < 0x8000 else struct.pack("<HH", 0x8000 | (n >> 16), n & 0xffff)
            body += e + b"\0\0"
    while len(body) % 4: body += b"\0"
    hsz = 28; sstart = hsz + 4 * len(strs)
    size = sstart + len(body)
    return struct.pack("<HHIIIIII", 0x0001, hsz, size, len(strs), 0, flags, sstart, 0) + b"".join(struct.pack("<I", x) for x in offs) + bytes(body)

def main(src, dst, perms):
    b = open(src, "rb").read()
    assert u16(b, 0) == 0x0003, "not AXML"
    psize, flags, utf8, strs = read_pool(b, 8)
    rest = bytearray(b[8 + psize:])
    i_up = strs.index("uses-permission")
    have = {s for s in strs}
    # find the first uses-permission start element and its end element
    o = 0; start = end = None
    while o < len(rest):
        typ, hsz, size = struct.unpack_from("<HHI", rest, o)
        if typ == 0x0102 and u32(rest, o + 20) == i_up and start is None: start = (o, size)
        if typ == 0x0103 and u32(rest, o + 20) == i_up and start is not None and end is None: end = (o, size)
        o += size
    assert start and end, "no uses-permission found"
    so, ssz = start; eo, esz = end
    # the attribute: android:name with a string value; locate it in the start element
    attr_start, attr_size, attr_count = u16(rest, so + 24), u16(rest, so + 26), u16(rest, so + 28)
    assert attr_count == 1, "uses-permission with extra attributes"
    a0 = so + 16 + attr_start
    added = 0
    insert = bytearray()
    for perm in perms:
        if perm in have:
            print("already has", perm); continue
        idx = len(strs); strs.append(perm)
        el = bytearray(rest[so:so + ssz])
        ao = a0 - so
        struct.pack_into("<I", el, ao + 8, idx)          # raw value
        struct.pack_into("<I", el, ao + 16, idx)         # typed value data (string)
        insert += el + rest[eo:eo + esz]
        added += 1
    if not added:
        open(dst, "wb").write(b); return
    rest[eo + esz:eo + esz] = insert
    pool = build_pool(flags, utf8, strs)
    out = bytearray(struct.pack("<HHI", 0x0003, 8, 0)) + pool + rest
    struct.pack_into("<I", out, 4, len(out))
    open(dst, "wb").write(out)
    print(f"added {added} permission(s) -> {dst}")

if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
