# OpenVPN section licensing

`libhardvpn_openvpn.so` is built from these pinned submodules. None of them is modified.

| Component | Pinned source (`V2rayNG/openvpn/third_party`) | License used |
|---|---|---|
| OpenVPN 3 core | `openvpn3`, `release/3.11.9` | MPL-2.0 (dual-licensed MPL-2.0 or AGPL-3.0) |
| Mbed TLS | `mbedtls`, `v3.6.8` | Apache-2.0 (dual-licensed Apache-2.0 or GPL-2.0-or-later) |
| Asio | `asio`, `asio-1-36-0` | Boost Software License 1.0 |
| LZ4 (`lib/` only) | `lz4`, `v1.10.0` | BSD 2-Clause |

The notice shipped inside the APK is `V2rayNG/app/src/main/assets/licenses/openvpn_NOTICE.txt`.
MPL-2.0 requires that recipients can obtain the source of the OpenVPN 3 files; the pinned
submodule provides it as long as this repository is public. If the core is ever modified, the
modified files must be published too. This file is documentation, not legal advice.
