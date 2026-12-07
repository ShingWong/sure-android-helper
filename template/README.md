<!-- SPDX-License-Identifier: MIT -->
# sure-apk Gradle template

This directory is hydrated by `sure-apk build`. It is deliberately generic: it
contains no product name, product URL, or product code.

- `*.tmpl` files are rendered with manifest values and the `.tmpl` suffix is
  removed. `__PACKAGE_PATH__` expands to the app id path.
- Pinned toolchain: Gradle 8.11.1 (wrapper properties + checksum), Android
  Gradle Plugin 8.10.1, Kotlin 2.1.21, JDK 17, compile/target SDK from the
  consumer manifest.
- `app/src/main/assets/placeholder.txt` is replaced by the consumer's
  `assetsDir` contents.
- Capabilities add permissions and components; the base shell adds none.
- The template does not sign. `sure-apk build --sign` or `sure-apk sign` signs
  with `apksigner` using environment/stdin secrets only.
