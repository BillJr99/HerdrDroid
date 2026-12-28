# libzstdpatch: the bundled zstd prefix-mode reader

`libzstdpatch.so` lets the 2.3.10 updater rebuild an APK from a `zstd --patch-from` patch. The
Kotlin side (`update.ZstdPatchReader`, `update.ZstdPatchReconstructor`) drives it: it supplies the
output buffer, bounds the total, hashes the result and checks cancellation, while the native side
references the installed APK as the prefix and streams the frame.

## Source and licence

Built from the zstd **1.5.7** release (`LICENSE.zstd.txt`, BSD-2-Clause; zstd is dual
GPL-2.0-or-BSD and this build takes the BSD side). No zstd source is committed; the build script
downloads the release.

## Rebuild

```
tools/build-zstd-patch.sh <ndk-dir> [zstd-version]   # version defaults to 1.5.7
```

Needs `cmake` and an NDK with `build/cmake/android.toolchain.cmake` (r27c was used). It builds the
four Android ABIs, strips them and writes them to `app/src/main/jniLibs/<abi>/libzstdpatch.so`, then
prints each sha256. The link uses `-Wl,-z,max-page-size=16384`, so every loadable segment is 16 KB
aligned for the 16 KB page size devices Android 15 introduced.

## Checksums and sizes (zstd 1.5.7, NDK r27c, 16 KB segments)

| ABI | bytes | sha256 |
|---|---:|---|
| arm64-v8a | 223,320 | `f7cb953d8984ceb9702489bcecdedbd247bb676be8a316cdf3cdcee25578517b` |
| armeabi-v7a | 136,020 | `872c731c797adc3a445474c6695417ffc09c4d3628b6af109e716bdc596dd454` |
| x86 | 391,868 | `e4ae62fbea81a914ac862c78f7f6321542a650dd3684e5cf5c4cfd9867b24046` |
| x86_64 | 372,312 | `3b650ee5bbcf14a420b49f888656c95f8720fecf40ef01150657aa8fc124a95c` |

`readelf -lW libzstdpatch.so | grep LOAD` reports `0x4000` for each segment.

## JNI contract

`ZstdPatchReader.nativeBegin(prefix, patch, maxWindow)` maps the prefix, creates a decoder, sets
the window limit, references the prefix, reads the frame header and refuses a window over the limit.
`nativeDeclaredSize` returns the frame's recorded content size (-1 when absent). `nativeStep` fills
the caller's buffer and returns its length, 0 at the end of the frame. `nativeClose` releases
everything. Errors throw `java.io.IOException`.
