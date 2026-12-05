# 第三方许可声明

本项目源码采用 **MIT** 许可，见仓库根目录的 [LICENSE](LICENSE)。
本文件列出项目分发物中包含的第三方组件及其许可，版本来自 `pc_agent/requirements.txt`、`pc_agent/requirements-build.txt` 与 `android/gradle/libs.versions.toml` 的实测钉版；许可字段来自各依赖随包 METADATA 或上游仓库。中文引号统一使用「」。

---

## 一、LGPLv3（弱传染性依赖）

| 项目 | 版本 | 许可 | 源码地址 |
| --- | --- | --- | --- |
| pystray（电脑端托盘图标） | 0.19.5 | LGPLv3 | <https://github.com/moses-palmer/pystray> |

**许可证据**：`.venv/Lib/site-packages/pystray-0.19.5.dist-info/METADATA` 中 `License: LGPLv3`，并随包附带 `COPYING.LGPL`（GNU Lesser General Public License, Version 3, 29 June 2007）。

**义务说明**：pystray 是本项目唯一的 LGPLv3 依赖，会被打进电脑端 `DeskLinkAgent.exe`。本项目未修改 pystray 源码，其许可全文随 Python 包提供，源码可通过上表地址获取。LGPLv3 允许在以动态/静态链接方式随程序分发时保留替换该库的权利；**如需替换，可自行 `pip install` 所需版本的 pystray 后重新打包**（电脑端打包命令见 `scripts/build-exe.ps1`，依赖清单见 `pc_agent/requirements.txt`）。

---

## 二、OFL-1.1（字体）

| 项目 | 版本 | 许可 | 源码地址 |
| --- | --- | --- | --- |
| 霞鹜文楷 / LXGW WenKai（`android/app/src/main/res/font/lxgw_title.ttf`，标题字体子集） | 字体内部版本 1.530 | SIL Open Font License 1.1 | <https://github.com/lxgw/LxgwWenKai> |

许可全文随字体分发，见 [LICENSES/LXGW-WenKai-OFL.txt](LICENSES/LXGW-WenKai-OFL.txt)（上游 `OFL.txt` 原文 + 本仓库子集中文说明）。
本仓库使用的是**子集**，原字体见上游地址；子集内部主名称已改为「DeskLink WenKai Subset」，未使用上游保留字体名「霞鹜」「霞鶩」「落霞孤鹜」「落霞孤鶩」「LXGW」，原名称声明已在该许可文件中保留。

---

## 三、Apache-2.0

| 项目 | 版本 | 许可 | 源码地址 |
| --- | --- | --- | --- |
| AndroidX Activity Compose | 1.9.2 | Apache-2.0 | <https://github.com/androidx/androidx> |
| Jetpack Compose（BOM 2024.09.03；ui / foundation / material3） | 2024.09.03 | Apache-2.0 | <https://github.com/androidx/androidx/tree/androidx-main/compose> |
| AndroidX DataStore Preferences | 1.1.1 | Apache-2.0 | <https://github.com/androidx/androidx> |
| OkHttp | 4.12.0 | Apache-2.0 | <https://github.com/square/okhttp> |
| kotlinx.serialization JSON | 1.7.3 | Apache-2.0 | <https://github.com/Kotlin/kotlinx.serialization> |
| kotlinx.coroutines（仅测试） | 1.8.1 | Apache-2.0 | <https://github.com/Kotlin/kotlinx.coroutines> |
| ZXing core | 3.5.3 | Apache-2.0 | <https://github.com/zxing/zxing> |
| Kotlin 编译插件 | 2.0.21 | Apache-2.0 | <https://github.com/JetBrains/kotlin> |
| Android Gradle Plugin（构建工具） | 8.7.3 | Apache-2.0 | <https://github.com/android/gradle-plugin> |
| aiohttp（含随包 llhttp 的 MIT 组件） | 3.14.5 | Apache-2.0 与 MIT | <https://github.com/aio-libs/aiohttp> |
| aiosignal | 1.4.0 | Apache-2.0 | <https://github.com/aio-libs/aiosignal> |
| frozenlist | 1.8.0 | Apache-2.0 | <https://github.com/aio-libs/frozenlist> |
| multidict | 7.2.1 | Apache-2.0 | <https://github.com/aio-libs/multidict> |
| propcache | 0.5.4 | Apache-2.0 | <https://github.com/aio-libs/propcache> |
| yarl | 1.25.1 | Apache-2.0 | <https://github.com/aio-libs/yarl> |
| packaging | 26.3 | Apache-2.0 或 BSD-2-Clause | <https://github.com/pypa/packaging> |

aiohttp 的 METADATA 写作 `License-Expression: Apache-2.0 AND MIT`：主体为 Apache-2.0，内嵌的 llhttp 为 MIT。

---

## 四、其余依赖（MIT / BSD / PSF 系）

| 项目 | 版本 | 许可 | 源码地址 |
| --- | --- | --- | --- |
| Pillow | 13.0.0 | MIT-CMU | <https://github.com/python-pillow/Pillow> |
| pywin32 | 312 | PSF-2.0 | <https://github.com/mhammond/pywin32> |
| aiohappyeyeballs | 2.7.1 | PSF-2.0 | <https://github.com/aio-libs/aiohappyeyeballs> |
| typing_extensions | 4.16.0 | PSF-2.0 | <https://github.com/python/typing_extensions> |
| six | 1.17.0 | MIT | <https://github.com/benjaminp/six> |
| attrs | 26.1.0 | MIT | <https://github.com/python-attrs/attrs> |
| iniconfig | 2.3.1 | MIT | <https://github.com/pytest-dev/iniconfig> |
| pluggy | 1.7.0 | MIT | <https://github.com/pytest-dev/pluggy> |
| pytest（仅测试） | 9.2.0 | MIT | <https://github.com/pytest-dev/pytest> |
| colorama | 0.4.6 | BSD-3-Clause | <https://github.com/tartley/colorama> |
| Pygments | 2.21.0 | BSD-2-Clause | <https://github.com/pygments/pygments> |
| idna | 3.20 | BSD-3-Clause | <https://github.com/kjd/idna> |

**一句话汇总**：除上表与前述 LGPLv3 / OFL-1.1 / Apache-2.0 组件外，其余运行时与测试依赖均为 MIT / BSD / PSF 系许可。

---

## 五、仅构建期使用、不随成品分发

| 项目 | 版本 | 许可 | 源码地址 |
| --- | --- | --- | --- |
| PyInstaller（打包工具） | 6.22.3 | GPL-2.0-or-later，带 bootloader 例外 | <https://github.com/pyinstaller/pyinstaller> |
| pyinstaller-hooks-contrib | 2026.10 | GPL-2.0-or-later，带例外 | <https://github.com/pyinstaller/pyinstaller-hooks-contrib> |
| altgraph | 0.17.5 | MIT | <https://github.com/sMGaeK/altgraph> |
| pefile | 2024.8.26 | MIT | <https://github.com/erocarrera/pefile> |
| pywin32-ctypes | 0.2.3 | MIT | <https://github.com/enthought/pywin32-ctypes> |
| setuptools | 84.2.1 | MIT | <https://github.com/pypa/setuptools> |
| JUnit 4（仅 JVM 单测） | 4.13.2 | EPL-1.0 | <https://github.com/junit-team/junit4> |

PyInstaller 的例外条款允许打包专有及开源程序，本项目只在生成 exe 时使用，运行时不依赖；JUnit 只参与 Android 单元测试，不进 APK。
