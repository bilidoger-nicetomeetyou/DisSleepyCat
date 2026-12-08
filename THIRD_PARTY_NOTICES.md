# Third-Party Notices

This repository ships prebuilt Android native libraries
(`app/androidApp/jniLibs/arm64-v8a/libdscnet.so` and
`app/androidApp/jniLibs/x86_64/libdscnet.so`). Those libraries combine the
project's JNI entry points with the EasyTier network engine.

## EasyTier

- Version: 2.0.3
- License: GNU Lesser General Public License v3.0 (LGPL-3.0)
- Upstream: https://github.com/EasyTier/EasyTier
- Source used for the build: the official crates.io registry release
  `https://static.crates.io/crates/easytier/easytier-2.0.3.crate`
  with SHA-256
  `d6bf22b6c9a09f179e8533fb60ad15c8381abd6ffecdab8f43e9c730a072e810`.

The library is built from that source by
`tools/android-net/build-easytier-android.sh`; the JNI wrapper and the full
build procedure are part of this repository. Anyone who receives a binary built
from this repository can therefore rebuild it from the corresponding source.

The LGPL-3.0 text is reproduced in `LICENSES/LGPL-3.0.txt`.

## Relinking

`libdscnet.so` is a combined shared library: the EasyTier code and the JNI
wrapper are linked together. The complete source of the wrapper, the pinned
EasyTier version, the pinned checksum, and the build script are published in
this repository so that recipients can modify EasyTier and rebuild the library.
No other LGPL-licensed component is known to be part of this repository.
