# Legacy direct builds of Studio with the local ADB backend

These notices apply to earlier versions. Current builds exclude the wireless ADB backend.

The repository license is unchanged. Nothing restricts modification, relinking or
reverse engineering for debugging changes to LGPL components.

- LibADB Android 3.1.1 by Muntashir Al-Islam and contributors. Apache-2.0
  option, with BSD-3-Clause portions by Cameron Gutman (2013) and Sam Palmer
  (2020). The source restrictions and changes are in tools/local_adb/upstream.py.
  https://github.com/MuntashirAkon/libadb-android/tree/3.1.1
- SPAKE2 Android 2.2.1 by Muntashir Al-Islam (2021), LGPL-3.0.
  https://github.com/MuntashirAkon/spake2-java/tree/2.2.1
  https://github.com/MuntashirAkon/spake2-c/tree/0d15933e5ba3e662cb01245a7ac0dc9fca3eac31
  Use the linked Java/JNI and C source revisions for source redistribution. To relink, place the built replacement AAR in STUDIO_ADB_DEPS and set
  the matching SHA-256 in tools/local_adb/prepare.py. Use a personal signing key and separate ID.
- Conscrypt Android 2.5.3 by the Android Open Source Project, Apache-2.0.
  https://github.com/google/conscrypt/tree/2.5.3
- Bouncy Castle bcprov, bcutil and bcpkix 1.81, MIT style.
  https://www.bouncycastle.org/
- AndroidX annotations 1.1.0, Apache-2.0, compile only.

License texts and notices are attached in this folder. No warranty.
