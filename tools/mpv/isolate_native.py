#!/usr/bin/env python3
"""Share MPV FFmpeg with Media3 while keeping IJK JNI separate.

The IJK JNI library is renamed via its ELF SONAME. Nextlib keeps its JNI
wrapper while sharing FFmpeg libraries supplied by the MPV AAR.
"""
import shutil
import struct
import sys
from pathlib import Path
from zipfile import ZipFile

RENAMES = {'libplayer.so': 'libijkplr.so'}
SHARED_FFMPEG = {'libavcodec.so', 'libavutil.so', 'libswresample.so', 'libswscale.so'}
MEDIAINFO_FFMPEG = {'libavcodec.so', 'libavformat.so', 'libavutil.so', 'libswscale.so'}


def isolate_elf(content, renames=RENAMES):
    data = bytearray(content)
    if data[:4] != b'\x7fELF':
        raise ValueError('Expected an ELF shared library')
    bits, endian = data[4], data[5]
    if bits not in (1, 2) or endian not in (1, 2):
        raise ValueError('Unsupported ELF format')
    order = '<' if endian == 1 else '>'
    header = struct.unpack_from(order + ('HHIIIIIHHHHHH' if bits == 1 else 'HHIQQQIHHHHHH'), data, 16)
    phoff, phentsize, phnum = header[4], header[8], header[9]
    loads, dynamic = [], None
    for n in range(phnum):
        p = struct.unpack_from(order + ('IIIIIIII' if bits == 1 else 'IIQQQQQQ'), data, phoff + n * phentsize)
        kind = p[0]
        offset, address, size = (p[1], p[2], p[4]) if bits == 1 else (p[2], p[3], p[5])
        if kind == 1:
            loads.append((address, address + size, offset))
        elif kind == 2:
            dynamic = (offset, size)
    if dynamic is None:
        raise ValueError('ELF has no dynamic segment')
    fmt = order + ('iI' if bits == 1 else 'qQ')
    step = struct.calcsize(fmt)
    entries = []
    for offset in range(dynamic[0], dynamic[0] + dynamic[1], step):
        tag, value = struct.unpack_from(fmt, data, offset)
        if tag == 0:
            break
        entries.append((tag, value))
    string_address = next((value for tag, value in entries if tag == 5), None)
    string_offset = next((offset + string_address - start for start, end, offset in loads
                          if string_address is not None and start <= string_address < end), None)
    if string_offset is None:
        raise ValueError('ELF dynamic string table not found')
    for tag, value in entries:
        if tag not in (1, 14):
            continue
        start = string_offset + value
        end = data.index(0, start)
        name = bytes(data[start:end]).decode('ascii')
        if name in renames:
            replacement = renames[name].encode('ascii')
            if len(replacement) != end - start:
                raise ValueError('ELF replacement must preserve string length')
            data[start:end] = replacement
    return bytes(data)


def strip_nextlib_aar(source, destination, libraries=SHARED_FFMPEG):
    destination.parent.mkdir(parents=True, exist_ok=True)
    removed = {}
    with ZipFile(source) as original, ZipFile(destination, 'w') as result:
        for item in original.infolist():
            path = Path(item.filename)
            if len(path.parts) == 3 and path.parts[0] == 'jni' and path.name in libraries:
                removed.setdefault(path.parts[1], set()).add(path.name)
                continue
            result.writestr(item, original.read(item))
    for abi in ('arm64-v8a', 'armeabi-v7a', 'x86'):
        if removed.get(abi) != libraries:
            raise ValueError('Unexpected Nextlib FFmpeg libraries for ' + abi)


def isolate_ijk(source, destination):
    if destination.exists():
        shutil.rmtree(destination)
    shutil.copytree(source, destination)
    for original in destination.glob('*/libplayer.so'):
        renamed = original.with_name('libijkplr.so')
        renamed.write_bytes(isolate_elf(original.read_bytes(), {'libplayer.so': 'libijkplr.so'}))
        original.unlink()


if __name__ == '__main__':
    if len(sys.argv) == 4 and sys.argv[1] == '--ijk':
        isolate_ijk(Path(sys.argv[2]), Path(sys.argv[3]))
    elif len(sys.argv) == 4 and sys.argv[1] in ('--nextlib', '--mediainfo'):
        libs = MEDIAINFO_FFMPEG if sys.argv[1] == '--mediainfo' else SHARED_FFMPEG
        strip_nextlib_aar(Path(sys.argv[2]), Path(sys.argv[3]), libs)
    else:
        raise SystemExit('Usage: isolate_native.py --ijk|--nextlib|--mediainfo input output')
