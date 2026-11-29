import struct
import tempfile
import unittest
from pathlib import Path
from zipfile import ZipFile

from isolate_native import MEDIAINFO_FFMPEG, SHARED_FFMPEG, isolate_elf, strip_nextlib_aar


def elf_fixture(bits):
    data = bytearray(512)
    data[:16] = b'\x7fELF' + bytes([bits, 1, 1]) + bytes(9)
    if bits == 2:
        struct.pack_into('<HHIQQQIHHHHHH', data, 16, 3, 183, 1, 0, 64, 0, 0, 64, 56, 2, 0, 0, 0)
        struct.pack_into('<IIQQQQQQ', data, 64, 1, 4, 0, 0x1000, 0, len(data), len(data), 0x1000)
        struct.pack_into('<IIQQQQQQ', data, 120, 2, 4, 0x100, 0x1100, 0, 64, 64, 8)
        entries = '<qQ'
    else:
        struct.pack_into('<HHIIIIIHHHHHH', data, 16, 3, 40, 1, 0, 52, 0, 0, 52, 32, 2, 0, 0, 0)
        struct.pack_into('<IIIIIIII', data, 52, 1, 0, 0x1000, 0, len(data), len(data), 4, 0x1000)
        struct.pack_into('<IIIIIIII', data, 84, 2, 0x100, 0x1100, 0, 32, 32, 4, 4)
        entries = '<iI'
    for index, item in enumerate(((5, 0x1180), (1, 1), (14, 1), (0, 0))):
        struct.pack_into(entries, data, 0x100 + index * struct.calcsize(entries), *item)
    data[0x180:0x18f] = b'\0libavcodec.so\0'
    data[0x1a0:0x1ae] = b'libavcodec.so\0'  # Not a dynamic dependency; must remain untouched.
    return bytes(data)


class IsolateNativeTest(unittest.TestCase):
    def test_rewrites_only_dynamic_names_for_both_elf_classes(self):
        for bits in (1, 2):
            with self.subTest(bits=bits):
                result = isolate_elf(elf_fixture(bits), {'libavcodec.so': 'libmvcodec.so'})
                self.assertEqual(b'\0libmvcodec.so\0', result[0x180:0x18f])
                self.assertEqual(b'libavcodec.so\0', result[0x1a0:0x1ae])

    def test_nextlib_reuses_mpv_libraries_and_keeps_its_wrapper(self):
        with tempfile.TemporaryDirectory() as temp:
            source, output = Path(temp) / 'in.aar', Path(temp) / 'out.aar'
            with ZipFile(source, 'w') as archive:
                archive.writestr('classes.jar', b'classes')
                for abi in ('arm64-v8a', 'armeabi-v7a', 'x86'):
                    archive.writestr(f'jni/{abi}/libmedia3ext.so', b'wrapper')
                    for name in SHARED_FFMPEG:
                        archive.writestr(f'jni/{abi}/{name}', b'old ffmpeg')
            strip_nextlib_aar(source, output)
            with ZipFile(output) as archive:
                self.assertEqual(b'classes', archive.read('classes.jar'))
                self.assertEqual(b'wrapper', archive.read('jni/x86/libmedia3ext.so'))
                self.assertNotIn('jni/x86/libavcodec.so', archive.namelist())

    def test_mediainfo_keeps_its_wrapper_and_removes_its_ffmpeg(self):
        with tempfile.TemporaryDirectory() as temp:
            source, output = Path(temp) / 'in.aar', Path(temp) / 'out.aar'
            with ZipFile(source, 'w') as archive:
                for abi in ('arm64-v8a', 'armeabi-v7a', 'x86'):
                    archive.writestr(f'jni/{abi}/libmediainfo.so', b'wrapper')
                    for name in MEDIAINFO_FFMPEG:
                        archive.writestr(f'jni/{abi}/{name}', b'old ffmpeg')
            strip_nextlib_aar(source, output, MEDIAINFO_FFMPEG)
            with ZipFile(output) as archive:
                self.assertEqual(b'wrapper', archive.read('jni/x86/libmediainfo.so'))
                self.assertNotIn('jni/x86/libavformat.so', archive.namelist())

    def test_rejects_non_elf_data(self):
        with self.assertRaises(ValueError):
            isolate_elf(b'not ELF')


if __name__ == '__main__':
    unittest.main()
