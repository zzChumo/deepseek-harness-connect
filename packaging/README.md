# DSH Connect — Windows x86_64 单文件安装器打包（可行性验证）

> 状态：2026-11-07 在 Android aarch64 proot 容器（Ubuntu 22.04.5 用户空间）中完成构建与静态验证。
> **没有在真实 Windows 上运行过安装器**；本文所有“已验证”均指 Linux 侧构建/PE 结构验证，Windows 行为需按第 7.5 节补测。

## 0. 结论（TL;DR）

| 项目 | 结果 |
| --- | --- |
| 技术方案 | Linux 上用 **NSIS 3.08（Debian/Ubuntu nsis 包，amd64-unicode stub）+ LZMA solid** 交叉构建单文件安装器 |
| 目标平台 | Windows x86_64（PE32+，64 位） |
| 产物 | `out/DSH-Connect-Setup-test.exe`，24,330,780 字节（约 23.2 MiB），单文件 |
| SHA-256 | `7c6aa6cc3163230032d5e95f928605a8db33b1b554c70209c8679eadc18af17f` |
| 内嵌内容 | 完整 Temurin JRE 17.0.21+9（Windows x64）+ 占位 `app/DSH Mobile.exe` + `app/app.jar`，共 318 个文件、129,392 KiB（install data 131,181,711 字节） |
| 安装目录 | `$PROGRAMFILES64\DSH Connect` |
| 快捷方式 | 开始菜单 + 桌面，名称 `DSH Connect`；卸载项显示在“程序和功能” |
| 验证 | `file` = PE32+ GUI x86-64；PE 头 machine=0x8664、magic=0x20b、subsystem=2；`7z` 16.02 无法解析 64 位 NSIS stub（已知限制，见 7.4） |
| 结论 | **打包链路可行**；剩余风险集中在 Windows 实机安装/卸载/快捷方式行为与代码签名，不在构建侧 |

快速构建（在本容器中已实测）：

```bash
cd /home/dsh/test/dsh-connect/packaging
./build-installer.sh --clean      # 默认：完整 JRE + 占位 app，约 1 分钟
file out/DSH-Connect-Setup-test.exe
sha256sum out/DSH-Connect-Setup-test.exe
```

---

## 1. 交付物与目录

```text
packaging/
├── build-installer.sh                 # 一键构建脚本（下载 JRE → 收集 app → makensis → 验证）
├── installer/
│   └── DSH-Connect.nsi                # NSIS 脚本（64 位 stub、快捷方式、卸载、注册表）
├── placeholder-app/
│   └── src/com/dshconnect/PlaceholderApp.java   # 最小 Swing 占位应用（可 --smoke-test）
├── README.md                          # 本文件
├── .gitignore                         # 忽略 cache/ build/ out/
├── cache/                             # 不提交：Temurin JRE zip + .sha256
├── build/                             # 不提交：stage/、classes/、makensis.log
└── out/                               # 不提交：安装器 + SHA256SUMS + BUILD-INFO.txt
```

`cache/`、`build/`、`out/` 均被 `packaging/.gitignore` 忽略，不要 `git add` 这些目录。

仓库其它文件（`app/`、`core/`、`desktop/`、`gradle/` 等）本次未改动；本次新增的只有 `packaging/`。（`git status` 里的 `settings.gradle.kts` 修改和 `desktop/` 未跟踪目录在任务开始前就已存在，不是本次改动。）

---

## 2. 本容器实测环境

```text
Linux localhost 6.12.69-android16-... aarch64 GNU/Linux
Ubuntu 22.04.5 LTS (Jammy)
```

| 工具 | 版本/说明 |
| --- | --- |
| makensis | **3.08-2**，来自 `apt-get install nsis`（arm64 包，自带 `Stubs/lzma_solid-amd64-unicode`） |
| JDK（Linux 侧） | `/usr/lib/jvm/java-17-openjdk-arm64`，javac 17.0.20.1；只用于编译占位 jar 和 Linux smoke test |
| python3 | 用于解压 zip 子集、解析 PE 头 |
| file / sha256sum / curl | 系统自带 |
| p7zip | 16.02（仅用于尝试检查安装器内容；**无法解析 64 位 NSIS**） |

> 注意：`/opt/jdk-*` 是 x86_64 JDK，本机是 aarch64，不能直接用于 Windows 目标；本流程用 arm64 JDK 17 + `--release 17` 编译平台无关的 jar，这是正确做法。

---

## 3. 依赖怎么装

### 3.1 NSIS（关键）

```bash
apt-get update
apt-get install -y nsis
makensis -VERSION      # 本容器输出：v3.08-2
file /usr/share/nsis/Stubs/lzma_solid-amd64-unicode
# PE32+ executable (GUI) x86-64 ...
```

**必须 NSIS >= 3.08**：3.08 才加入 64 位安装器支持；脚本中的 `Target amd64-unicode` 会生成 PE32+ 的 64 位安装器。NSIS 默认 stub 是 32 位 PE32，不满足本任务对 PE32+ 的要求。

Ubuntu 的 nsis 包同时带有 `Plugins/amd64-unicode/`（其中 `nsDialogs.dll`、`System.dll` 等是 PE32+ x86-64），MUI2 在 64 位目标下会使用这些插件；已确认这些文件存在。

本容器实测 **apt 方式可用且很快**，没有使用 SourceForge 回退。若目标机 apt 不可用：
- 优先从 Ubuntu/Debian 镜像下载同版本 `nsis` 的 arm64/amd64 `.deb`，`dpkg -x` 解包后把 `usr/bin` 与 `usr/share/nsis` 放到 PATH/`NSISDIR` 能识别的位置；
- 或从 [NSIS SourceForge](https://sourceforge.net/projects/nsis/files/) 下载源码构建（需要 `scons`、C 编译器以及 `mingw-w64` 来生成 Windows stub），成本明显更高；
- SourceForge 的 3.11 发布页只有 Windows 安装包和源码，没有 Linux 预编译二进制；看到旧教程里的 Linux tarball 链接时，先确认对应版本仍在发布页上。

### 3.2 其它依赖

```bash
apt-get install -y curl python3 file ca-certificates
# 占位 app 需要 JDK >= 17（本容器已有）：
/usr/lib/jvm/java-17-openjdk-arm64/bin/javac -version
```

`build-installer.sh` 会检查：`bash`、`python3`、`sha256sum`、`file`、`makensis`（并校验 >= 3.08）、JDK >= 17（仅占位模式）。缺少时给出对应安装命令。

---

## 4. JRE 从哪来

### 4.1 下载源与版本

使用 Adoptium API（会自动 302 到 GitHub release）：

```bash
curl -fL --retry 3 --retry-delay 5 --connect-timeout 30 \
  -o packaging/cache/temurin17-jre-win-x64.zip \
  https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jre/hotspot/normal/eclipse
```

本容器实际拿到 **Eclipse Temurin JRE 17.0.21+9（Windows x64, hotspot, normal）**：

| 项目 | 值 |
| --- | --- |
| 缓存文件 | `packaging/cache/temurin17-jre-win-x64.zip` |
| zip 大小 | 43,860,024 字节（41.8 MiB） |
| zip 内条目 | 380 个；解压后 131,118,969 字节 |
| 顶层目录 | `jdk-17.0.21+9-jre/` |
| SHA-256 | `fe4656bd78fb09812dc38c49da777f79cc33e7ee435a254be82f9e7f40d9d117` |

`.sha256` 文件由脚本写入，内容形如：

```text
fe4656bd78fb09812dc38c49da777f79cc33e7ee435a254be82f9e7f40d9d117  temurin17-jre-win-x64.zip
```

### 4.2 缓存与校验

`build-installer.sh` 的逻辑：
1. 若 `cache/temurin17-jre-win-x64.zip` 和 `.sha256` 都存在，先校验；不匹配则删除重下。
2. 没有缓存才 `curl -fL --retry 3` 下载到 `.part`，确认大小 > 20 MB 后改名。
3. 每次构建都打印 JRE sha256；可用 `JRE_SHA256=...` 环境变量强制校验固定版本。
4. `cache/` 已在 `.gitignore` 中，**不要提交**（GPL 二进制 + 体积）。

> Adoptium 的 `latest/17/ga` URL 会随版本更新而漂移。要完全可复现，请把 `JRE_URL` 换成具体 build 的 URL，并同时设置 `JRE_SHA256`。

### 4.3 完整 runtime vs 测试子集

- 默认 `FULL_JRE=1`：解压**完整** JRE（316 个文件）到 `app/runtime/`，安装后是真正可启动的 bundled runtime，更接近最终 app-image。
- `FULL_JRE=0`：只解压 `release` + `bin/*.exe` + `bin/*.dll`（含 `bin/server/jvm.dll`），99 个文件、约 23,167 KiB，仅用于快速验证路径/体积；**该子集缺少 `lib/modules` 等文件，安装后 `javaw` 无法真正启动 Java 应用**。子集实测安装器约 6.6 MB（6.63 MB 左右，随文件时间戳有几十 KB 波动）、makensis 9–12 秒。

### 4.4 许可提示

Temurin 二进制按 GPLv2 + Classpath Exception 分发；对外发布时需要随包附带 JRE 的 `legal/`（本流程 `FULL_JRE=1` 会原样包含）和 NOTICE。正式发布前请让法务/合规确认；不要只发子集 runtime 而漏掉许可证文件。

---

## 5. 怎么构建（一键脚本）

### 5.1 常用命令

```bash
cd /home/dsh/test/dsh-connect/packaging

# 默认：完整 JRE + 占位 app，输出 out/DSH-Connect-Setup-test.exe（约 1 分钟）
./build-installer.sh

# 干净构建（清 build/ 和 out/，保留 JRE cache）
./build-installer.sh --clean

# 快速小体积测试（约 6.6 MB，但 runtime 不完整、无法启动）
FULL_JRE=0 ./build-installer.sh

# 换成真实 app-image（jpackage / Launch4j 产物），不下载 JRE、不编译占位 app
APP_SRC=/path/to/app-image \
LAUNCHER='app\DSH Connect.exe' \
LAUNCHER_ARGS='' \
LAUNCHER_ICON='app\DSH Connect.exe' \
./build-installer.sh

./build-installer.sh --help
```

### 5.2 环境变量

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `FULL_JRE` | `1` | `1` 完整 JRE；`0` 仅 `bin` 子集（测试用） |
| `APP_SRC` | 空 | 非空时直接复制该 app-image 目录到 stage/app，跳过 JRE 下载与占位 app |
| `OUT_FILE` | `out/DSH-Connect-Setup-test.exe` | 安装器输出路径（可含空格） |
| `PRODUCT_VERSION` | `0.0.0-test` | 显示版本（注册表 DisplayVersion、UI） |
| `VI_VERSION` | `0.0.0.0` | PE VERSIONINFO 的四段数字版本 |
| `LAUNCHER` | `app\runtime\bin\javaw.exe` | 快捷方式目标（相对 `$INSTDIR`） |
| `LAUNCHER_ARGS` | `-jar "$INSTDIR\app\app.jar"` | 快捷方式参数；NSIS 转义写法见脚本 |
| `LAUNCHER_ICON` | `app\DSH Mobile.exe` | 快捷方式/DisplayIcon 图标（相对 `$INSTDIR`） |
| `JRE_URL` | Adoptium latest 17 GA URL | JRE 下载地址 |
| `JRE_ZIP` | `cache/temurin17-jre-win-x64.zip` | JRE zip 缓存路径 |
| `JRE_SHA256` | 空 | 非空时强制校验 JRE zip 哈希 |
| `SMOKE_TEST` | `1` | 占位模式：在 Linux JDK 上运行 `java -jar app.jar --smoke-test` |
| `KEEP_BUILD` | `1` | `0` 构建成功后删除 `build/` |

脚本参数：`--clean`、`--help`；没有隐式 `apt-get install`，依赖需按第 3 节装好。

### 5.3 脚本内部流程

1. 检查工具和 NSIS 版本（>= 3.08），检查 amd64 stub。
2. 下载/校验 JRE；`FULL_JRE=1` 时用 Python zipfile 解压全部条目到 `build/stage/app/runtime/`（剥离顶层目录），否则只解压子集。
3. 用本机 JDK 17 `javac --release 17` 编译 `PlaceholderApp.java`，`jar --main-class` 打包成 `app/app.jar`；`SMOKE_TEST=1` 时在 Linux 上跑一次 `--smoke-test`。
4. 把 `runtime/bin/javaw.exe` 复制成 `app/DSH Mobile.exe`（带空格的 PE 占位文件，用于验证路径处理）。
5. `makensis -V3` 编译 `installer/DSH-Connect.nsi`，输出到 `out/`，同时把日志写入 `build/makensis.log`。
6. 用 `file` + Python 解析 PE 头（machine/magic/subsystem）做断言；失败直接退出非 0。
7. 写入 `out/SHA256SUMS`、`out/BUILD-INFO.txt`（含 JRE 哈希、payload 数量、PE 信息、构建时间）。

实际执行的 makensis 命令（脚本会拼出完整路径）：

```bash
makensis -V3 \
  -DSTAGE_DIR="$PWD/build/stage" \
  -DOUTFILE="$PWD/out/DSH-Connect-Setup-test.exe" \
  -DPRODUCT_VERSION=0.0.0-test \
  -DVI_VERSION=0.0.0.0 \
  -DESTIMATED_SIZE_KB=129392 \
  -DLAUNCHER='app\runtime\bin\javaw.exe' \
  -DLAUNCHER_ARGS='-jar $\"$INSTDIR\app\app.jar$\"' \
  -DLAUNCHER_ICON='app\DSH Mobile.exe' \
  installer/DSH-Connect.nsi
```

### 5.4 接到真实 app-image

两条现实路线：

- **jpackage（Windows runner 上生成 app-image）**：产物根目录有 `DSH Connect.exe`、`app/`、`runtime/`。用
  `APP_SRC=<app-image 目录> LAUNCHER='app\DSH Connect.exe' LAUNCHER_ARGS='' LAUNCHER_ICON='app\DSH Connect.exe' ./build-installer.sh`。
  脚本会把整个 app-image 复制到 `$INSTDIR\app\` 下，快捷方式指向 `$INSTDIR\app\DSH Connect.exe`。
- **Launch4j 生成 launcher**：把 launcher exe 和 Temurin runtime 组织成类似目录，同样用 `APP_SRC` + `LAUNCHER` 覆盖；`LAUNCHER_ARGS` 一般为空。

`APP_SRC` 模式已经用假 app-image 验证过：4 个文件、147,168 字节的安装器成功生成，`BUILD-INFO` 中快捷键目标正确为 `$INSTDIR\app\DSH Connect.exe`。

---

## 6. 安装器行为

### 6.1 基本属性

- 单文件：`DSH-Connect-Setup-test.exe`，NSIS 自解压，LZMA solid 压缩。
- 64 位 PE32+（`Target amd64-unicode`），**不能**在 32 位 Windows 上运行。
- `RequestExecutionLevel admin`：安装/卸载会触发 UAC。
- 安装目录：`$PROGRAMFILES64\DSH Connect`（默认 `C:\Program Files\DSH Connect`），目录页可修改；用 `InstallDirRegKey` 记住上次路径。
- UI：MUI2，英文；页面为 Welcome → Directory → InstFiles → Finish；卸载为 Confirm → InstFiles。
- Finish 页有 “Run DSH Connect” 勾选项，执行 `$INSTDIR\app\runtime\bin\javaw.exe -jar "$INSTDIR\app\app.jar"`。

### 6.2 文件布局（安装后）

```text
C:\Program Files\DSH Connect\
├── Uninstall.exe
└── app\
    ├── DSH Mobile.exe          # 占位 PE（当前是 javaw.exe 的副本，将来放 Launch4j/jpackage launcher）
    ├── app.jar                 # 占位 Swing jar
    └── runtime\                # 完整 Temurin JRE 17（FULL_JRE=1）或子集（FULL_JRE=0）
        ├── bin\javaw.exe
        ├── bin\server\jvm.dll
        ├── lib\modules
        ├── release
        └── legal\ ...
```

`File /r` 保留了 `app/` 下的全部相对路径；`DSH Mobile.exe`、`DSH Connect` 等带空格名称在 NSIS 中均按引号处理。

### 6.3 快捷方式

`SetShellVarContext all`（所有用户）：

| 位置 | 路径 |
| --- | --- |
| 开始菜单 | `C:\ProgramData\Microsoft\Windows\Start Menu\Programs\DSH Connect.lnk` |
| 桌面 | `C:\Users\Public\Desktop\DSH Connect.lnk` |
| 开始菜单卸载项 | `...\Programs\Uninstall DSH Connect.lnk` |

快捷方式属性：

```text
目标:   $INSTDIR\app\runtime\bin\javaw.exe
参数:   -jar "$INSTDIR\app\app.jar"
图标:   $INSTDIR\app\DSH Mobile.exe
名称:   DSH Connect
```

> 换成真实 launcher 时，只需 `LAUNCHER=app\DSH Connect.exe`、`LAUNCHER_ARGS=''`、`LAUNCHER_ICON=app\DSH Connect.exe`。

### 6.4 注册表 / “程序和功能”

写入 64 位注册表视图（脚本中 `SetRegView 64`）：

```text
HKLM\Software\DSH Connect
    InstallDir = <安装目录>
    Version    = 0.0.0-test

HKLM\Software\Microsoft\Windows\CurrentVersion\Uninstall\DSH Connect
    DisplayName          = DSH Connect
    DisplayVersion       = 0.0.0-test
    Publisher            = DSH Connect
    InstallLocation      = <安装目录>
    DisplayIcon          = <安装目录>\app\DSH Mobile.exe,0
    UninstallString      = "<安装目录>\Uninstall.exe"
    QuietUninstallString = "<安装目录>\Uninstall.exe" /S
    NoModify             = 1
    NoRepair             = 1
    EstimatedSize        = 129392 (KB，构建时 du -sk 估算)
```

因此会出现在控制面板“程序和功能”（Windows 10/11 的“应用和功能”）中，带卸载入口。

### 6.5 卸载

- 卸载程序由 `WriteUninstaller` 在安装时生成到 `$INSTDIR\Uninstall.exe`。
- 卸载动作：删除开始菜单/桌面快捷方式 → 删除上述两个注册表键 → `RMDir /r "$INSTDIR\app"` → 删除 `Uninstall.exe` → 删除安装目录。
- 不会删除 `%APPDATA%` 等用户数据（当前占位 app 不写用户数据）。
- 支持静默：`Uninstall.exe /S`（注册表 `QuietUninstallString`）。
- 未加入“应用正在运行”检测、未加入重启后删除逻辑；文件被占用时 `RMDir /r` 可能留下残留（Windows 实测时需关注）。

### 6.6 静默安装

NSIS 标准参数（供 CI 使用）：

```bat
DSH-Connect-Setup-test.exe /S
DSH-Connect-Setup-test.exe /S /D=C:\Program Files\DSH Connect
```

`/D=` 必须是最后一个参数且不加引号（NSIS 约定）。

---

## 7. 验证记录

### 7.1 `file` 与 PE 头

```console
$ file out/DSH-Connect-Setup-test.exe
out/DSH-Connect-Setup-test.exe: PE32+ executable (GUI) x86-64 (stripped to external PDB), for MS Windows
```

Python 解析（脚本 `verify_pe` 使用的同一逻辑）：

```console
MZ: True
e_lfanew: 0x80
PE sig: b'PE\x00\x00'
machine: 0x8664            # IMAGE_FILE_MACHINE_AMD64
sections: 10
opt magic: 0x20b           # PE32+
subsystem: 2               # IMAGE_SUBSYSTEM_WINDOWS_GUI
SizeOfImage: 405504
```

结论：**PE32+ / x86-64 / GUI**，符合要求。

### 7.2 体积与哈希

| 文件 | 大小 | SHA-256 |
| --- | --- | --- |
| `out/DSH-Connect-Setup-test.exe` | 24,330,780 字节（23.21 MiB） | `7c6aa6cc3163230032d5e95f928605a8db33b1b554c70209c8679eadc18af17f` |
| `cache/temurin17-jre-win-x64.zip` | 43,860,024 字节 | `fe4656bd78fb09812dc38c49da777f79cc33e7ee435a254be82f9e7f40d9d117` |

载荷与压缩：

```text
Payload files:        318
Payload size:         129,392 KiB (du -sk)
Install data:         131,181,711 bytes
Compressed data:      24,235,032 / 131,245,675 bytes (18.5%)
Installer total:      24,330,780 bytes
makensis:             59 s
```

对照：`FULL_JRE=0` 子集实测约 6.63 MB（两次运行分别为 6,627,831 / 6,635,074 字节）、101 个文件、23,167 KiB payload、makensis 9–12 秒；字节级差异来自文件时间戳。

> 注意：重新构建时 JRE 文件的 mtime 会变，安装器字节数和 SHA-256 也会变化；表中是本次交付产物的值。

构建耗时（本容器，aarch64 proot）：解压 JRE 约 3 秒，makensis 约 59 秒，总计约 1 分钟。payload 再大一倍时预计 2 分钟左右，仍可接受。

### 7.3 内嵌文件（能证明什么）

`build/makensis.log`（`-V3`）显示：

```text
Processed 1 file, writing output (amd64-unicode)
Output: ".../out/DSH-Connect-Setup-test.exe"
Install data: (131181711 bytes)
Uninstall code+data: (21296 bytes)
Total size: 24330780 / 131327599 bytes (18.5%)
```

stage 目录：

```console
$ find build/stage/app -type f | wc -l
318
$ du -sh build/stage/app
127M    build/stage/app
```

### 7.4 32 位对照验证与 7-Zip 限制

p7zip 16.02 **无法解析 64 位 NSIS stub**：

```console
$ 7z l out/DSH-Connect-Setup-test.exe
Open ERROR: Can not open the file as [Nsis] archive
```

为了确认 `File /r` 的路径处理，另用同一份 `.nsi` 去掉 `Target amd64-unicode` 编了一个 32 位临时对照包（只用于本地检查，不交付），`7z l` 能正常列出：

```text
app/DSH Mobile.exe
app/runtime/bin/javaw.exe
app/app.jar
app/runtime/release
app/runtime/bin/WinFallbackLookup.dll
app/runtime/bin/api-ms-win-core-console-l1-1-0.dll
...
```

这证明：带空格文件名、`app/runtime/` 多级目录、大量 DLL 都被正确嵌入；64 位包与 32 位包使用同一脚本/同一 `File /r` 逻辑。7-Zip 打不开 64 位包是**检查工具的限制**，不是安装器损坏。

### 7.5 未验证项（重要）

以下必须在真实 Windows 上补测：

- 双击安装、UAC 提权、目录选择页、Finish 页启动勾选；
- 开始菜单/桌面快捷方式是否生成、目标/参数/图标是否正确；
- “程序和功能”是否显示、`EstimatedSize`/图标是否正常；
- 卸载是否删干净、静默 `/S` 是否工作；
- 完整 JRE 安装后 `javaw -jar app.jar` 是否能启动 Swing 占位窗口（预期可以，但未实测）；
- 杀毒/SmartScreen 行为（无签名，可能被拦）；
- Windows ARM64 上通过 x64 模拟运行的情况（未测）。

---

## 8. 已知限制与注意事项

1. **未在 Windows 实机运行**：当前只完成构建和 PE/结构验证；安装逻辑、快捷方式、卸载均未跑过。
2. **占位 app**：`app/DSH Mobile.exe` 只是 `javaw.exe` 的副本，`app/app.jar` 是 1.9 KB 的 Swing 占位；不是真实应用。`FULL_JRE=1` 时 runtime 完整，理论上可启动占位 jar；`FULL_JRE=0` 时缺少 `lib/modules`，不能真正运行 Java。
3. **无代码签名**：安装器/卸载器/launcher 都未签名，Windows 可能弹 SmartScreen；正式发布需签名（Linux 上可用 `osslsigncode`，或 Windows CI 的 `signtool`）。
4. **仅 64 位**：PE32+ stub，32 位 Windows 无法运行；未做 32 位安装器。
5. **UI 仅英文**、默认 NSIS 图标/品牌文字；未做简体中文语言表、自定义图标、许可页。
6. **无升级逻辑**：未检测旧版本、未先静默卸载旧版；重复安装只会覆盖文件并覆盖注册表项。
7. **无运行中检测**：卸载时 app 正在运行会导致部分文件删不掉，可能留下残留。
8. **全用户安装**：写 `HKLM` + `Program Files`，必须管理员；没有 per-user 安装选项。
9. **JRE 版本漂移**：`latest/17/ga` 会变；构建记录里有 sha，但默认脚本不固定版本。要可复现请固定 `JRE_URL` + `JRE_SHA256`。
10. **JRE 许可**：完整模式会带 `legal/` 和 `NOTICE`；正式发布前确认合规，子集模式会丢失 license 文件，不能用于发布。
11. **7-Zip 检查限制**：16.02 不能读 64 位 NSIS；本文用 32 位对照包验证路径结构。若需直接检查 64 位包，可在 x86_64 Windows/Linux 上用较新的 7-Zip 试试（未验证）。
12. **NSIS 版本较旧**：3.08-2 是 Ubuntu 22.04 仓库版本（2021 年）；64 位 stub 是较新的功能，Windows 实机兼容性需测试。升级到 3.11 需要自行构建或换发行版。另外，NSIS 的 amd64 target 对**插件回调**支持有限（[bug #1198](https://sourceforge.net/p/nsis/bugs/1198/)，作者回复 “Callbacks are not supported on AMD64 targets”）；本安装器只用 MUI2/标准指令，未使用插件回调。将来若加入 nsProcess/System 回调等插件，必须在 Windows 实测或升级 NSIS。
13. **LZMA solid**：安装时解压 129 MB 数据，低端机首次安装可能较慢；压缩字典 32 MB，构建内存约数百 MB。
14. **`EstimatedSize` 是估算值**（`du -sk`），不是精确安装后占用。
15. **安装器/卸载器位数**：安装器是 PE32+；卸载器由 NSIS 运行时生成，本文未单独验证其 PE 位数（标准 NSIS 行为，控制面板可正常显示）。
16. **未做文件关联、开机自启、服务、自动更新**。

---

## 9. Windows 上给 JVM 应用做原生 exe 启动器的可选方案

> 本节只做调研和结论；本仓库实际验证的是“最简方案”（javaw + 快捷方式）。没有安装/运行 Launch4j、jpackage、GraalVM。

### 9.1 已采用并验证（构建层面）：`javaw.exe -jar app.jar` 快捷方式

当前安装器就是这条路线：NSIS 在 Linux 上直接生成 `.lnk`，目标 `$INSTDIR\app\runtime\bin\javaw.exe`，参数 `-jar "$INSTDIR\app\app.jar"`。占位 jar 用 Linux JDK 17 编译（`--release 17`）并在 Linux 上 smoke test 通过；同一份 bytecode 在 Windows JRE 17 上语义一致（未在 Windows 实跑）。

- 能做什么：无额外工具、Linux/aarch64 可全链路构建；runtime 内置；启动参数透明，排障时改成 `java.exe` 即可看控制台。
- 缺点：进程名/任务栏是 `javaw.exe`；没有独立 exe、图标、版本信息；快捷方式参数可被用户改；jar 可被替换；无单实例、无启动失败提示；对“专业安装包”观感较差。
- 适合：内测、占位、或作为后续 launcher 的临时方案。

### 9.2 Launch4j（3.50）

官方文档明确它是跨平台工具，Linux 下用 `launch4j ./demo/l4j/config.xml` 运行（[Launch4j docs](https://launch4j.sourceforge.net/docs.html)）；3.11 起提供 Linux 64-bit 的 windres/ld（[changelog](https://launch4j.sourceforge.net/changelog.html)）。

- Linux 能否构建：**x86_64 Linux 可以**（官方脚本 + 自带 `windres`/`ld`；也有 Ant/Maven 插件）。**本容器是 aarch64**，自带工具是 x86_64 二进制，未实测；理论上可安装 aarch64 的 mingw-w64 并用 `launch4j.bindir` 指过去，或换 x86_64 runner。
- 是否内置 JRE：**否**。它只生成 launcher exe；需要配置 `<jre><path>runtime</path></jre>` 指向随安装包分发的 runtime，和本 NSIS 方案组合正好。
- 优点：真正的 `.exe`，可配置图标、VERSIONINFO、单实例 mutex、splash、JRE 版本检查、错误提示；成熟、免费（BSD/MIT）。
- 缺点：生成的 wrapper 传统上是 32 位 PE 头（x64 Windows 通过 WOW64 运行并启动 64 位 JRE；JNI 头是 beta 且仅 32 位，具体版本需实测）；需要 windres/ld 工具链；XML 配置；不产出安装器；签名要额外做。
- 结论：如果一定要“原生 exe 启动器”且不想引入 Windows runner，这是最现实的第三方方案；用 `APP_SRC` + `LAUNCHER` 接本脚本即可。

### 9.3 jpackage（JDK 17）

Oracle 官方文档写明：*“Each format must be built on the platform it runs on, there is no cross-platform support.”*（[jpackage 17 docs](https://docs.oracle.com/en/java/javase/17/docs/specs/man/jpackage.html)）

- Linux 能否构建 Windows 产物：**不能**。Windows 的 app-image / exe / msi 必须在 Windows 上生成；exe/msi 还需要 WiX 3.x（Windows 侧）。Linux 上只能生成 Linux app-image/deb/rpm。
- 是否内置 JRE：**是**。jpackage 调 jlink 生成 `runtime/`，app-image 自带；`--type app-image` 产物含 `DSH Connect.exe`、`app/`、`runtime/`。
- 优点：官方、一站式；自动 launcher；支持 jlink 裁剪、图标、VERSIONINFO、快捷方式选项、升级 UUID；产出 exe/msi 安装器。
- 缺点：必须有 Windows runner；定制安装目录/卸载项/UI 不如 NSIS 灵活；WiX 依赖；代码签名仍要另配。
- 结论：**生产环境的推荐主路线**是在 Windows CI 上 `jpackage --type app-image`，再把 app-image 交给本仓库的 NSIS 脚本做单文件安装器（保留 `$PROGRAMFILES64`、快捷方式、卸载控制）；或者直接用 jpackage 自带 exe 安装器（放弃 NSIS 定制）。

### 9.4 其它方案（仅结论）

| 方案 | Linux→Windows | 说明 |
| --- | --- | --- |
| GraalVM `native-image` | 基本不行 | 需要目标平台工具链；Linux 交叉编译 Windows 不受官方支持/实验性，构建复杂度高 |
| WinRun4J | 可以（Java） | 老项目、社区小；功能类似 Launch4j |
| exe4j | 可以（Java） | 商业授权；功能全但需付费 |
| JSmooth | 不推荐 | 多年未维护 |
| IzPack | 可以 | 是安装器框架，不是 launcher；与本任务 NSIS 重叠 |

### 9.5 建议路线

1. **立即可用**：保持当前 `javaw.exe -jar` 快捷方式（本仓库已验证构建链路）。
2. **近期**：在 Windows CI 上 `jpackage --type app-image` 生成自带 runtime 的 app-image → `APP_SRC` 交给本脚本 → NSIS 单文件安装器。这样 launcher、图标、VERSIONINFO、runtime 都由官方工具产出。
3. **若必须在纯 Linux 构建原生 launcher**：在 x86_64 Linux 上用 Launch4j 生成 `DSH Connect.exe`（`<jre><path>runtime</path>`），再与 Temurin runtime 一起用 `APP_SRC` 打包；aarch64 上需先解决 mingw-w64 工具链。
4. **不建议**：为了一个 launcher 引入 GraalVM 交叉编译；也不要在 Linux 上硬做 jpackage Windows 产物。

---

## 10. 关键命令速查（本容器实测）

```bash
# 1) 依赖
apt-get update && apt-get install -y nsis curl python3 file
makensis -VERSION    # v3.08-2

# 2) 下载 JRE（缓存在 packaging/cache，已 .gitignore）
cd /home/dsh/test/dsh-connect/packaging
curl -fL --retry 3 --retry-delay 5 --connect-timeout 30 \
  -o cache/temurin17-jre-win-x64.zip \
  https://api.adoptium.net/v3/binary/latest/17/ga/windows/x64/jre/hotspot/normal/eclipse
sha256sum cache/temurin17-jre-win-x64.zip
# fe4656bd78fb09812dc38c49da777f79cc33e7ee435a254be82f9e7f40d9d117

# 3) 一键构建（完整 JRE，约 1 分钟）
./build-installer.sh --clean

# 4) 验证
file out/DSH-Connect-Setup-test.exe
# PE32+ executable (GUI) x86-64 ...
sha256sum out/DSH-Connect-Setup-test.exe
# 7c6aa6cc3163230032d5e95f928605a8db33b1b554c70209c8679eadc18af17f
python3 - <<'PY'
import struct
b = open('out/DSH-Connect-Setup-test.exe','rb').read(16384)
e = struct.unpack_from('<I', b, 0x3c)[0]
print(hex(struct.unpack_from('<H', b, e+4)[0]))          # 0x8664
opt = e+24
print(hex(struct.unpack_from('<H', b, opt)[0]))          # 0x20b
print(struct.unpack_from('<H', b, opt+68)[0])            # 2
PY

# 5) 快速小体积版本（不可真正启动 Java）
FULL_JRE=0 ./build-installer.sh
```

---

## 11. 后续 TODO（给接手的人）

- [ ] 在 Windows 10/11 x64 实机完整走一遍安装、快捷方式、控制面板、卸载、静默安装/卸载。
- [ ] 固定 JRE build（`JRE_URL` + `JRE_SHA256`），避免 latest 漂移。
- [ ] 把占位 app 换成真实 app-image：jpackage（Windows CI）或 Launch4j（x86_64 Linux），设置 `APP_SRC`/`LAUNCHER`/`LAUNCHER_ICON`。
- [ ] 代码签名（`osslsigncode` 或 Windows `signtool`），加时间戳；验证 SmartScreen。
- [ ] 增加升级逻辑（检测旧版本、静默卸载、`--win-upgrade-uuid` 或 NSIS 版本比较）。
- [ ] 增加运行中检测、安装/卸载日志、错误回滚。
- [ ] 简体中文 UI、许可页、自定义图标/品牌位图。
- [ ] 评估是否直接用 jpackage 自带 exe 安装器，替代 NSIS。

---

## 12. 参考

- [Adoptium API](https://api.adoptium.net/) / [Eclipse Temurin](https://adoptium.net/)
- [NSIS 官网](https://nsis.sourceforge.io/) / [NSIS SourceForge](https://sourceforge.net/projects/nsis/files/)
- [jpackage 17 docs](https://docs.oracle.com/en/java/javase/17/docs/specs/man/jpackage.html)
- [Launch4j docs](https://launch4j.sourceforge.net/docs.html) / [Launch4j changelog](https://launch4j.sourceforge.net/changelog.html)
