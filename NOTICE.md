# Astralshore NOTICE

Astralshore (formerly StarSea / IslandRelay)
Copyright 2026 Astralshore Contributors

This product's original source code is licensed under the Apache License,
Version 2.0 (see [LICENSE](LICENSE)).

This project integrates the standalone face-payment animation engine from
Siderealocean (Apache License 2.0, Copyright 2026 Siderealocean Contributors).

---

## Third-Party Components & Separate Licenses

The third-party binary artifacts bundled under `app/libs/` and declared Gradle
dependencies are **NOT** covered by Astralshore's Apache License 2.0 and remain
governed by their respective upstream licenses and required notices:

1. **AstraIsland Official Public SDK (`app/libs/astraisland-sdk-0.1.3.aar`)**
   - Required Notice: Copyright 2026 MuYuanXing / AstraIsland
   - Upstream: https://astraflow.cc/island/ (`MuYuanXing/AstraIsland-Developers`)
   - SHA-256: `dfac528518e446e3d880979a448bf1607d682ac8cc56bb375e79b3bdea72f449`
   - License: **PolyForm Noncommercial License 1.0.0**
     (https://polyformproject.org/licenses/noncommercial/1.0.0)
   - **Important**: Strictly for **noncommercial use only**. Any distribution of
     compiled builds incorporating this AAR must preserve the PolyForm
     Noncommercial License 1.0.0 terms (or URL) and the `Required Notice:` line
     above; commercial use requires separate permission from its copyright
     holder or removing the `astraisland-sdk` dependency.

2. **libxposed (`app/libs/libxposed-api-102.jar`, `app/libs/libxposed-interface-102.jar`)**
   - Upstream: https://github.com/libxposed/libxposed
   - SHA-256 (`libxposed-api-102.jar`): `a515dd7a53cd7a47c05e101dff77d61acb3091a97b20a885b9ea3494412db985`
   - SHA-256 (`libxposed-interface-102.jar`): `08711eceb0ffb64cbade3536fa7bb48a5fe3420dfdb1e3edde12cea006ae207f`
   - License: **Apache License, Version 2.0**
     (https://www.apache.org/licenses/LICENSE-2.0)

3. **Kotlin Standard Library (`org.jetbrains.kotlin:kotlin-stdlib`)**
   - License: **Apache License, Version 2.0**
     (https://www.apache.org/licenses/LICENSE-2.0)

4. **Gradle Wrapper (`gradle/wrapper/gradle-wrapper.jar`)**
   - Upstream: https://gradle.org/ (Gradle 8.11.1)
   - SHA-256: `2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046`
   - License: **Apache License, Version 2.0**
     (https://www.apache.org/licenses/LICENSE-2.0)
