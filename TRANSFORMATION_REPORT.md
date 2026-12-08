# Grid Engine: AIX → Rocky Linux 9 Transformation Report (Option B)

Branch: `aix-to-rocky9` (base commit `6a5407d56`)
Date: 2026-12-07, updated 2026-12-08 (OpenSSL 3, Java 21, hwloc, GUI)
Build and test host: Rocky Linux 9.9 (Blue Onyx), kernel 5.14.0-741, x86_64, GCC 11, glibc 2.34.
Nothing used is specific to a 9.x minor release, so the result applies to Rocky Linux 9.8 as well. It was not tested on 9.8 itself.

## 1. Summary

The AIX-specific code of Grid Engine was **transformed, not removed**. A new build mode, `aimk -aix-on-linux`, compiles Grid Engine's **AIX code paths** (`-DAIX -DAIX51`) with GCC on Rocky Linux. Each AIX-only construct has a Linux equivalent next to it. The original AIX code is kept and is still selected when building on real AIX.

| Item | Result |
|---|---|
| AIX code kept for AIX builds | Yes. For every changed C file, the code an AIX compiler sees is unchanged (checked with `unifdef`, §6.1) |
| AIX code path builds on Rocky 9 | Yes. Daemons, clients, DRMAA, BerkeleyDB spooling, qmon, qmake, qtcsh and rsh build with 0 errors |
| AIX code path runs on Rocky 9 | Yes. Install, load and memory reporting, batch/array/sync/interactive/pty jobs, suspend/resume/delete, and accounting including `maxvmem` |
| Native Linux build still works | Yes, rebuilt from the same source with 0 errors (checked before the OpenSSL 3 / Java 21 / hwloc work; not rebuilt since) |
| CSP security mode (OpenSSL 3.5) | Yes. Ported to the OpenSSL 1.1/3 API (§4.6). Demo cluster runs in CSP mode with SHA-256 / RSA-2048 certificates |
| Java 21 (JNI, JGDI, DRMAA-Java, JSV, GUI installer, JMX in qmaster) | Yes. Ported from Java 1.4/1.5 (§4.7). The qmaster JMX server runs in an embedded Java 21 JVM |
| Core binding and topology (hwloc 2.4) | Yes. PLPA replaced by a PLPA → hwloc compatibility layer (§4.8). `qsub -binding` binds jobs |
| GUI | `qmon` (Motif) and the Java GUI installer run on Rocky 9 (§4.9, §6.6, §9) |
| Files changed | 41 files modified, 4 files added (+1281 / −264 lines incl. a 700-line IzPack class override). No files deleted |

The earlier removal-based approach is saved at `~/sge-port-backup/removal_approach.patch` (with its report). This approach is saved at `~/sge-port-backup/option_b_side_by_side.patch`.

## 2. Method

### 2.1 Two kinds of macro

The transformation depends on separating two kinds of preprocessor macro:

| Macro | Set by | Meaning |
|---|---|---|
| `AIX`, `AIX43`, `AIX51`, `LINUX`, … | Grid Engine's build script `aimk` (`-D…`) | Which **Grid Engine code path** is compiled |
| `_AIX` | AIX compilers (xlc, gcc on AIX) | The code is **really being compiled for AIX** |
| `__linux__`, `__GLIBC__` | GCC on Linux / glibc headers | The code is being compiled for Linux / glibc |

`aimk -aix-on-linux` defines `AIX` and `AIX51` but not `_AIX`. That lets each AIX block choose between the original and the translation:

```c
#if defined(AIX)
#  if defined(_AIX)
     /* original AIX code, unchanged */
#  else
     /* Linux translation of the same logic */
#  endif
#endif
```

When the only difference is a feature, the code tests the feature instead of the OS, for example `#if … && defined(VDSUSP)`.

### 2.2 Steps

1. **Inventory.** List every reference to the AIX macros and every AIX-only file (`grep -rn 'AIX\|_AIX'`).
2. **Make the AIX path compile on Linux.** Add the `-aix-on-linux` build mode and translate the AIX compiler and linker settings.
3. **Let the compiler find the AIX APIs.** Build with `make -k`. Each `fatal error: <hdr>.h` or `no member named …` points to an AIX-only API (`procinfo.h`, `nlist.h`, `libperfstat.h`, `statvfs.f_basetype`).
4. **Review behaviour, not just compilation.** Some AIX code compiles on Linux but behaves wrongly there (`/dev/ptc`, `LIBPATH`, the OpenSSL retry workaround). These were found by reading each AIX block.
5. **Translate each construct** with the `_AIX` guard, keeping the AIX algorithm and changing only the system interface.
6. **Run it.** Install, run jobs, and compare against the native Linux build. Running exposed a bug in the original AIX code (§5).
7. **Check AIX is unaffected.** Preprocess the old and new source as AIX would and compare (§6.1).

## 3. Build and run

### 3.1 Packages

```sh
sudo dnf -y install dnf-plugins-core
sudo dnf config-manager --set-enabled crb          # libtirpc-devel is in CRB
sudo dnf -y install gcc make tcsh bison flex libtirpc-devel openssl-devel \
    pam-devel ncurses-devel libdb-devel perl-core hwloc-devel \
    libXt-devel motif-devel libXpm-devel
# Java 21, OpenSSL 3, GUI
sudo dnf -y install java-21-openjdk-devel openssl openssl-devel ant ant-junit junit \
    xterm tigervnc-server xorg-x11-server-Xvfb \
    xorg-x11-fonts-misc xorg-x11-fonts-75dpi xorg-x11-fonts-100dpi \
    xorg-x11-fonts-ISO8859-1-75dpi xorg-x11-fonts-ISO8859-1-100dpi
# Java build dependencies not packaged for Rocky 9 (IzPack 4.1.1, JavaCC 5.0,
# swing-layout 1.0.3) from Maven Central; writes source/build_private.properties
source/scripts/rocky9_java_deps.sh ~/sge-deps
```

### 3.2 Build the AIX code path on Rocky Linux

```sh
cd source
F="-aix-on-linux -no-dump -spool-berkeleydb"   # CSP/SSL, Java, GUI installer, hwloc all on
./aimk $F -only-depend
scripts/zerodepend
./aimk $F depend
./aimk $F                      # output: AIX51_ON_X86_64/, CLASSES/, libs/jgdi/build/, clients/gui-installer/dist/
```

`JAVA_HOME` is detected from `java` on the `PATH` (§4.7 J1); set it explicitly to pick another JDK. The native Linux build is the same without `-aix-on-linux` (output: `LINUXAMD64/`). Delete the build directory after changing `aimk` flags, because make does not rebuild objects when only the flags change. Don't use `-only-core` for incremental builds of this configuration: it also switches off core binding (`PLPA=0`).

### 3.3 Install and start (demo cluster: CSP mode + JMX)

```sh
export SGE_ROOT=/opt/sge-rocky9
sudo mkdir -p $SGE_ROOT && sudo chown <admin_user> $SGE_ROOT
echo Y | SGE_ROOT=$SGE_ROOT scripts/distinst -local -aix-on-linux -nobdb -noexit -all lx-amd64
cd $SGE_ROOT
sudo SGE_ROOT=$SGE_ROOT ./inst_sge -m -x -csp -auto <auto_install.conf>   # CSP security mode
sudo SGE_ROOT=$SGE_ROOT ./inst_sge -add-jmx -auto <auto_install.conf>     # JMX server in qmaster
source $SGE_ROOT/default/common/settings.sh
```

The auto-install file used for the demo is `~/sge-auto-rocky9.conf` (ports 6464/6465, JMX 6466, `SGE_JVM_LIB_PATH=/usr/lib/jvm/java-21-openjdk/lib/server/libjvm.so`, BerkeleyDB spooling). `distinst -aix-on-linux` installs the `AIX51_ON_X86_64` binaries as architecture `lx-amd64`, and now also the system OpenSSL 3 libraries and `openssl` binary (§4.6 O8). Re-run `distinst` with `sudo` after a rebuild, because the installer makes the binaries root-owned.

## 4. Transformation log

### 4.1 Build system: AIX toolchain → GNU toolchain (`aimk`, `scripts/distinst`)

| # | AIX setting | Linux equivalent | Notes |
|---|---|---|---|
| B1 | — | New option `aimk -aix-on-linux`: `BUILDARCH=AIX51`, `COMPILE_ARCH=AIX51_ON_<machine>`, `TARGET_64BIT` | The runtime arch string stays `lx-amd64` |
| B2 | `xlc_r` / `xlC_r` | `gcc` / `g++` | |
| B3 | `-Wl,-brtl` (AIX runtime linking) | Default ELF dynamic linking | |
| B4 | `-Wl,-bbigtoc` (TOC overflow) | Not needed | The TOC is an XCOFF concept |
| B5 | `-bmaxdata:0x80000000` (32-bit data segment) | Not needed | 64-bit address space |
| B6 | `-Wl,-G`, `-bM:SRE -bE:lib.exp -bnoentry`, `scripts/ldAix` | `gcc -shared -fPIC` | ELF exports all global symbols, so export lists aren't needed. `ldAix` is kept for AIX |
| B7 | `-liconv -lc` | Dropped | iconv is part of glibc |
| B8 | `crypt()` in AIX libc | `-lcrypt` | |
| B9 | Sun RPC/XDR in AIX libc | `-I/usr/include/tirpc -ltirpc` | glibc ≥ 2.32 removed RPC |
| B10 | `-D_LARGE_FILES` | `-D_FILE_OFFSET_BITS=64` | Large-file switch in each libc |
| B11 | `_ALL_SOURCE` (AIX default feature macro) | `-D_GNU_SOURCE` | |
| B12 | `-DGETHOSTBYNAME_R3`, `-DGETHOSTBYADDR_R5` (AIX `hostent_data` variants) | `-DGETHOSTBYNAME_R6`, `-DGETHOSTBYADDR_R8` | Selects the glibc 6- and 8-argument variants already in `sge_hostname.c` |
| B13 | `-DUSE_SGE_UNSETENV` | Dropped | glibc has `unsetenv()` |
| B14 | `LIBPATH` / `-blibpath` | `-Wl,-rpath,$ORIGIN/../../lib/<arch>` | |
| B15 | Motif under `/usr/lpp` | `/usr/lib64`, plus `-I/usr/include/freetype2` (Motif 2.3 includes Xft) | |
| B16 | — | `-DHAS_AIX5_PERFLIB`, `-fcommon` | Selects the in-process perfstat collectors (translated, §4.2). GCC ≥ 10 needs `-fcommon` |
| B17 | `3rdparty/qmake/AIX51`, `3rdparty/qtcsh/AIX51` (committed configure output) | The build directory is seeded from the committed Linux configuration | GNU make and tcsh configure for the host C library. Running `configure` again on this host produced a broken setup (`REMOTE = stub`, no `-DLINUX`) |
| B18 | — | `distinst -aix-on-linux` installs `AIX51_ON_<machine>` as `lx-amd64` | |

### 4.2 C code: AIX APIs → Linux equivalents

| # | File | AIX construct | Linux translation |
|---|---|---|---|
| C1 | `daemons/common/pdc.c` (includes) | `<procinfo.h>` | `<dirent.h>`, `<sys/stat.h>`, `<ctype.h>` |
| C2 | `daemons/common/pdc.c` (`psRetrieveOSJobData`) | `getprocs()` with `struct procsinfo`, matching processes whose `pi_pgrp` equals the job's OS job ID | Scan `/proc/<pid>/stat` with the same matching and bookkeeping. Field mapping: `pi_pgrp`→pgrp, `pi_ru.ru_utime/ru_stime`→utime/stime ÷ `_SC_CLK_TCK`, `pi_start`→`btime` + starttime ÷ ticks, `pi_dvm+pi_tsize+pi_dsize`→vsize (bytes), `pi_drss+pi_trss`→rss × page size, `pi_uid`→owner of `/proc/<pid>` |
| C3 | `daemons/common/pdc.c` (job usage summing) | AIX missing from the platform list (bug in the original code, §5) | Translated AIX path added, so `vmem`/`maxvmem` are reported |
| C4 | `libs/uti/sge_getloadavg.c` | `<nlist.h>`, `<libperfstat.h>`, `perfstat_cpu_total()` load average (fixed point, `1 << SBITS`) | `/proc/loadavg` (1/5/15-minute averages) |
| C5 | `libs/uti/sge_loadmem.c` | `perfstat_memory_total()`: `real_total/real_free/pgsp_total/pgsp_free` in 4 KB frames | `/proc/meminfo`: `MemTotal`, `MemAvailable` (`MemFree` if missing), `SwapTotal`, `SwapFree`, in kB |
| C6 | `utilbin/fstype.c` | `statvfs().f_basetype` (fs type name: `jfs2`, `nfs4`, …) | Type name of the longest matching mount point in `/proc/self/mounts`, after `realpath()` |
| C7 | `daemons/common/err_trace.c` | `strncmp("nfs", statvfs.f_basetype, 3)` | `statfs().f_type == 0x6969` (`NFS_SUPER_MAGIC`, covers nfs3 and nfs4) |
| C8 | `libs/uti/sge_pty.c` | Pty master clone device `/dev/ptc` | `/dev/ptmx` |
| C9 | `libs/sgeobj/sge_var.c` | Shared-library variable `LIBPATH` (used for the job environment and the shared-library security check) | `LD_LIBRARY_PATH` |
| C10 | `libs/comm/cl_ssl_framework.c` | Ignore `SSL_ERROR_SYSCALL` (workaround for an AIX OpenSSL thread bug) | Limited to real AIX, so real errors surface on Linux |
| C11 | `libs/uti/test_sge_lock_fifo.c` | Test skipped because of poor AIX pthread scaling | Limited to real AIX, so the test runs on Linux |
| C12 | `libs/uti/sge_lock.h` | — | The glibc `LOCK_READ`/`LOCK_WRITE` clash fix now also applies to the AIX path (`__linux__`) |
| C13 | `3rdparty/remote/rlogin.c` | termios `VDSUSP` (delayed suspend, AIX only) | Feature test `defined(VDSUSP)` |

### 4.3 Scripts

| # | File | AIX construct | Linux translation |
|---|---|---|---|
| S1 | `dist/util/resources/loadsensors/ibm-loadsensor` | `uptime` "load average:" parsing | `/proc/loadavg` |
| S2 | same | `su - root -c svmon -G` (4 KB frames), `/usr/lpp/bos/aix_release.level` | `/proc/meminfo` (no root needed) |
| S3 | same | ksh-only `cmd \| read a b c` (on bash the `read` runs in a subshell and the values are lost), `bc` | One `awk` program. `bc` is not installed on Rocky by default |

The AIX branch of the script is unchanged and still runs when `uname -s` is `AIX`.

### 4.4 AIX code that needed no change

Each of these AIX blocks was reviewed. It is portable, or its AIX branch is chosen by the arch string `aix43`/`aix51`. The transformed binaries report `lx-amd64`, so the existing Linux branches run.

| Location | AIX content | Why no change |
|---|---|---|
| `setosjobid.c`, `execd_ck_to_do.c` | OS job ID = process group (`getpgrp()`) | POSIX. Verified: `addgrpid` equals the job's PGID, and suspend/resume/delete reach the whole group (§6.3) |
| `ptf.c`, `ptf.h` | 32-bit OS job ID, priority range 20/-20 | Same as Linux |
| `sge_nprocs.c` | `sysconf(_SC_NPROCESSORS_ONLN)` | POSIX |
| `sge_monitor.c` | `<malloc.h>`, `mallinfo` | Available in glibc |
| `sge_os.c` | `<sys/select.h>` | Available on Linux |
| `sge_unistd.h` | `SETPGRP` = `setpgrp()` | Same as Linux |
| `procfs.c` | Not compiled for AIX | The AIX path uses the translated collector (C2) |
| `sge_log.h`, `k5dcelogin.c`, qmon Xmt/spinbox, qtcsh, qmake | Guarded by the compiler macro `_AIX`/`aix` | Not defined on Linux, so the Linux code is used automatically |
| `rshd.c` | `_PATH_DEFPATH "/usr/bin:/bin"` | Same value as glibc `<paths.h>` |
| `dist/util/arch`, `arch_variables`, `inst_execd.sh` (`CopyIBMLoadSensor`), `inst_qmaster.sh`, `maui.sh`, `jgdish`, `run_util.sh`, `qmon_queue.c` | Chosen by the arch string `aix*` | Linux branches already exist |

### 4.5 Rocky Linux 9 toolchain fixes (needed for any Linux build)

| # | File | Problem on Rocky 9 | Fix |
|---|---|---|---|
| R1 | `dist/util/arch` | Kernel 5.14 not recognised (`UNSUPPORTED-…lx-amd64`) | Kernel patterns 3.x and later accepted |
| R2 | `aimk` (Linux block) | GCC ≥ 10 defaults to `-fno-common`; GCC 11 warnings fail the build under `-Werror` | `-fcommon`, `-Werror` removed (`-Wall` kept) |
| R3 | `aimk` (Linux block) | glibc ≥ 2.32 removed Sun RPC/XDR | libtirpc |
| R4 | `aimk` (qtcsh) | Missing XDR symbols when linking qtcsh | `-ltirpc` on Linux hosts |
| R5 | `aimk` (Linux block) | Motif headers need `ft2build.h` | `-I/usr/include/freetype2` |
| R6 | `aimk.site` | Hard-coded `/tools/PKG/db-4.4.20`, `/tools/PKG/openssl-0.9.8q` | System `libdb-devel`/`openssl-devel` on Linux hosts |
| R7 | `3rdparty/qmake/remote-sge.c` | `<rpc/types.h>` removed from glibc | `<sys/param.h>` |
| R8 | `3rdparty/jemalloc/jemalloc.c` | `<sys/sysctl.h>` removed in glibc 2.32 | Not included on Linux |
| R9 | `3rdparty/qtcsh/sh.proc.c` | `union wait` removed in glibc 2.24 | `int` status on glibc (as in upstream tcsh) |
| R10 | `libs/spool/berkeleydb/sge_bdb.c` | Berkeley DB 5.3 removed the RPC client API | Guarded by `#ifdef DB_RPCCLIENT`. Local spooling is unaffected |

### 4.6 CSP security: OpenSSL 0.9.8 → OpenSSL 3.5

All changes are selected by `OPENSSL_VERSION_NUMBER`, so builds against an old OpenSSL (as on the original AIX hosts) compile the original code, except O3.

| # | File | Problem with OpenSSL 1.1 / 3 | Change |
|---|---|---|---|
| O1 | `libs/comm/cl_ssl_framework.c` (commlib, loads libssl with `dlsym`) | Functions removed in 1.1: `CRYPTO_set_id_callback`, `CRYPTO_set_locking_callback`, `CRYPTO_num_locks` (OpenSSL now locks itself), `SSL_library_init`, `SSL_load_error_strings`, `ERR_free_strings`, `X509_OBJECT_free_contents`. `dlsym` failed, so no CSP connection was possible | Small compat functions (no-ops, or `OPENSSL_init_ssl()`) are assigned to the same function pointers; the rest of commlib is unchanged |
| O2 | same | Functions renamed: `SSLv23_method` → `TLS_method`, `sk_num/sk_value` → `OPENSSL_sk_num/_value`, `X509_STORE_get_by_subject` → `X509_STORE_CTX_get_by_subject`, `SSL_get_peer_certificate` → `SSL_get1_peer_certificate` (3.0). `SSL_[CTX_]{get,set}_options` are functions, `SSL_CTRL_OPTIONS` is gone; `STACK` is `OPENSSL_STACK`; `CRYPTO_free` has file/line arguments | `dlsym` the new names; option macros call the new functions |
| O3 | same (CRL check) | `X509_STORE_CTX` is opaque, a stack variable no longer compiles | `X509_STORE_CTX_new()/_free()` (exist in every OpenSSL version, so this also applies to old OpenSSL) |
| O4 | same | Cipher list `RC4-MD5:NULL-MD5` isn't available in OpenSSL 3 (RC4 is legacy, MD5 MACs and NULL ciphers are rejected at security level 2) | `HIGH:!aNULL:!eNULL:!MD5:!RC4:!3DES` for OpenSSL ≥ 1.1 |
| O5 | same | `TLS_method` negotiates TLS 1.3, whose post-handshake session tickets the single-handshake commlib design never expected | Maximum protocol TLS 1.2 (`SSL_CTRL_SET_MAX_PROTO_VERSION`) |
| O6 | `utilbin/sge_passwd.c` (`sgepasswd`) | `EVP_CIPHER_CTX` opaque; `ERR_load_crypto_strings` is a macro; RC4 (sgepasswd file format) is only in the "legacy" provider | Heap cipher context; no-op error-string loader; load the `legacy` and `default` providers. Keeps the file format |
| O7 | `aimk` | Rocky 9 ships no static `libssl.a`/`libcrypto.a`; `sge_shepherd` and `sgepasswd` didn't link | Link `-lssl -lcrypto` (shared) when the static libraries are missing |
| O8 | `scripts/distinst`, `scripts/distinst.site` | Libraries expected in `/tools/PKG/openssl-0.9.8q/lib` | Use `/usr` (`lib64`, soversion 3) when `/tools/PKG` is absent; installs `lib/lx-amd64/libssl.so*`, `libcrypto.so*` and `utilbin/lx-amd64/openssl` |
| O9 | `dist/util/sgeCA/sge_ca`, `sge_ssl.cnf`, `sge_ssl_template.cnf` | CA signed certificates with MD5 and created 1024-bit keys; OpenSSL 3 (and the RHEL 9 crypto policy) rejects both | `-md sha256`, `default_md = sha256`, `default_bits = 2048` |

### 4.7 Java: JDK 1.4/1.5 → OpenJDK 21

| # | File | Problem with JDK 21 | Change |
|---|---|---|---|
| J1 | `aimk.site` | `JAVA_HOME` detection parsed `java version "1.x"`; JDK 9+ prints `openjdk version "21.0.x"` | Parse both forms, resolve the `alternatives` symlink |
| J2 | `aimk` | `JAVA_LFLAGS` pointed at `jre/lib/<cpu>/server` (gone since JDK 9) | `$JAVA_HOME/lib/server` |
| J3 | `aimk` | The Java build calls aimk again for the JNI libraries and lost `-aix-on-linux`, `-no-dump` etc. | Pass the build-variant options and the build directory (`AIMK_SRC_ARCH`) to ant |
| J4 | `build.properties`, `libs/jdrmaa/build.xml`, 4 NetBeans `project.properties` | `-source/-target 1.4/1.5/1.6` (JDK 21 accepts 8 or later) | 1.8 (class files still run on Java 8+) |
| J5 | `libs/jgdi/build.xml`, `libs/jgdi/cullconv/build.xml` | Ant `<javah>`: the `javah` tool was removed in JDK 10 | `<javac nativeheaderdir=…>` (`javac -h`), headers copied to the names the C code includes |
| J6 | `libs/jgdi/build.xml`, `libs/jdrmaa/build.xml`, `inst_qmaster.sh` | JVM option `-d64` was removed in JDK 10 (JVM refuses to start) | Only for JDK < 10 / only if the JVM accepts it |
| J7 | `libs/jgdi/src/.../management/ConnectorBootstrap.java` (+ new `AgentConfigurationError.java`) | The qmaster JMX agent was a copy of JDK-internal code: `sun.management.Agent`, `AgentConfigurationError`, `FileSystem`, `sun.rmi.server.UnicastServerRef`, `com.sun.jmx.remote.internal.RMIExporter`, `JMXPluggableAuthenticator`. JDK 9+ modules don't export them | Rewritten on public APIs: `RMIJRMPServerImpl` + `RMIConnectorServer`, JAAS `LoginContext` / password file authentication, `java.nio` POSIX permission check, own error class with the same codes |
| J8 | `3rdparty/IzPack/src/lib/.../compiler/Packager.java` (new override of the IzPack 4.1.1 class, Apache 2.0) | IzPack 4.1.1 always creates a `Pack200` packer; `java.util.jar.Pack200` was removed in JDK 14 | Pack200 code removed; jars are stored normally |
| J9 | `build.xml` | The Hadoop integration (`herd`) needs Hadoop 0.20.203 jars, which aren't available | Built only when `hadoop.home` contains them |
| J10 | `dist/util/install_modules/inst_qmaster.sh` | Installer accepted only Java `1.[45678]` and looked for `lib/amd64/server/libjvm.so` | Accept JDK 9+ version strings; find `lib/server/libjvm.so` |
| J11 | `scripts/rocky9_java_deps.sh` (new) | Build expected IzPack, JavaCC, swing-layout, junit, ant under `/tools/PKG` | Fetches them from Maven Central (SHA-1 checked) / uses the Rocky packages, writes `build_private.properties` |

### 4.8 Core binding: PLPA → hwloc

PLPA (Portable Linux Processor Affinity) was discontinued in 2009 in favour of hwloc and isn't packaged for Rocky 9. AIX had no core binding at all; the AIX code path on Linux now gets the Linux implementation.

| # | File | Change |
|---|---|---|
| H1 | `libs/uti/hwloc_compat/plpa.h` (new) | Compatibility layer: the 9 PLPA functions, `plpa_cpu_set_t` and `PLPA_CPU_*` macros Grid Engine uses, implemented with hwloc 2 (packages, cores, PUs) and `sched_setaffinity(2)`. Found instead of the real `<plpa.h>` through the include path, so `sge_binding_hlp.c`, `shepherd_binding.c` and `loadcheck.c` are unchanged |
| H2 | `aimk` | `-DPLPA`, `-I../libs/uti/hwloc_compat`, `-lhwloc` when `libplpa.a` is missing and `hwloc.h` exists (Linux and `-aix-on-linux`) |
| H3 | `libs/uti/sge_binding_hlp.h` | `PLPA_LINUX` (the binding code gate) also for the AIX path built on Linux (`AIX && !_AIX && __linux__ && PLPA`) |
| H4 | `libs/sgeobj/sge_conf.c` | `ENABLE_BINDING` default was `true` only `#ifdef LINUX`, so the AIX path never bound jobs (`binding=NULL`); same default now for the AIX path on Linux |
| H5 | `utilbin/loadcheck.c` | `loadcheck -cb` diagnostic also for `PLPA_LINUX` |

### 4.9 GUI (qmon)

| # | File | Problem | Change |
|---|---|---|---|
| G1 | `clients/qmon/Q` (→ `dist/qmon/Qmon`, compiled into qmon), `clients/qmon/qmon_main.ad` | Font names ended in `-*-*`. Rocky 9 bitmap fonts are `iso10646-1` (2-byte) unless the ISO8859-1 font packages are installed; Motif then drew every 2 characters as one empty box (screenshot 02) | Request `-iso8859-1`; install `xorg-x11-fonts-ISO8859-1-75dpi/100dpi` |

## 5. Findings in the original AIX code

| # | Finding | Effect on AIX | Action taken |
|---|---|---|---|
| F1 | The 2005 commit `ef9b8585e` ("PDC for AIX") added the `getprocs()` collector but not the step in `pdc.c` that sums process usage into job totals | `vmem`/`maxvmem` were never reported for AIX jobs | Fixed for the Linux translation (C3). Left unchanged for real AIX, because of F2 and because it can't be tested here |
| F2 | AIX collector: `vmem = pi_dvm + pi_tsize + pi_dsize` adds pages (`pi_dvm`) to bytes (`pi_tsize`, `pi_dsize`) | `vmem` would be wrong if F1 were fixed | Not changed. Recommended fix on AIX: `pi_dvm * getpagesize() + …` |
| F3 | AIX collector: `pid_t index;` is passed uninitialised to `getprocs()`, which expects 0 for the first call | The process-table scan may start at a random position or return nothing | Not changed. Recommended fix on AIX: `pid_t index = 0;` |
| F4 | The AIX build never reported the `cpu` load value (`get_cpu_load` exists only under `TEST_AIX51`) | No `cpu` in `qhost -F` on AIX | Behaviour kept: the AIX path on Linux reports no `cpu` either. The native Linux build does report it |

## 6. Verification

### 6.1 The AIX code is unchanged for AIX builds

Every changed C/H file was preprocessed from both the original (`git show HEAD:…`) and the transformed source, with `unifdef -D_AIX -DAIX -DAIX51 -ULINUX -U__linux__` (with and without `HAS_AIX5_PERFLIB`). Comments and blank lines were stripped and the results compared.

- **Identical:** `err_trace.c`, `fstype.c`, `sge_getloadavg.c`, `sge_loadmem.c`, `sge_var.c`, `sge_pty.c`, `sge_lock.h`, `cl_ssl_framework.c`, `test_sge_lock_fifo.c`, `remote-sge.c`.
- **Identical apart from layout or an always-false term:** `pdc.c` (indentation, plus `|| (defined(AIX) && !defined(_AIX))`) and `sge_bdb.c` (one condition split over three lines, same tokens, when the Berkeley DB 4.4 macros are defined).
- **Feature tests that are true on AIX:** `rlogin.c` (`VDSUSP` is defined by AIX termios), `sh.proc.c` (AIX libc is not glibc), `jemalloc.c` (`MOZ_MEMORY_LINUX` is unset on AIX).

All `aimk` changes are inside `if ( $AIX_ON_LINUX == 1 )` or behind `uname -s == Linux` checks. The real AIX branches, `xlc_r` and `ldAix` among them, are unchanged.

Re-check after the OpenSSL 3 / Java 21 / hwloc work, additionally assuming the OpenSSL 0.9.8 of the original AIX hosts (`-DOPENSSL_VERSION_NUMBER=0x0090811f`) and no PLPA (whitespace ignored):

- **Identical:** `err_trace.c`, `fstype.c`, `loadcheck.c`, `sge_binding_hlp.h`, `sge_bdb.c`, `sge_conf.c`, `sge_getloadavg.c`, `sge_loadmem.c`, `sge_lock.h`, `sge_pty.c`, `sge_var.c`, `test_sge_lock_fifo.c`, `remote-sge.c`.
- **`cl_ssl_framework.c`, `sge_passwd.c`:** only additional `#if OPENSSL_VERSION_NUMBER >= …` blocks, which are false for OpenSSL 0.9.8, plus two changes that do apply to AIX: the CRL check uses `X509_STORE_CTX_new()/_free()` instead of a stack variable (O3), and `sge_passwd.c` reaches its stack cipher context through a pointer. Both are equivalent with OpenSSL 0.9.8 but couldn't be compiled on AIX here.
- Java, Ant and the hwloc layer are not used by the AIX build (AIX has no `-DPLPA`; `aix51` was already built with `-no-java -no-jni`).

### 6.2 Build

| Build | Result |
|---|---|
| `aimk -aix-on-linux …` (clean) | 0 errors. Core, qmon, rsh/rshd/rlogin, qmake and qtcsh built |
| `aimk …` (native Linux, clean) | 0 errors. Same components |
| Compile flags for the AIX path | `-DAIX -DAIX51 -DHAS_AIX5_PERFLIB`, no `-DLINUX` |
| Translated code is linked in | `pdc.o` calls `opendir`/`readdir` (no `getprocs`); `sge_loadmem.o` contains `/proc/meminfo`; `fstype` contains `/proc/self/mounts` |

### 6.3 Runtime: AIX code path on Rocky 9 (`/tmp/sge-aix`, ports 6454/6455, execd started as root)

| Test | Result |
|---|---|
| `inst_sge -m -x -auto` | qmaster and execd running |
| `qhost -F` | `arch=lx-amd64`, `num_proc=2`, load averages, `mem_total=7.383G`, `mem_free`, `mem_used` |
| Batch job, 3-task array job, `qsub -sync y` | All ran, exit 0 |
| `qrsh -now y hostname` | rc 0 |
| `qrsh -now y -pty y tty` | `/dev/pts/1` (pty from `/dev/ptmx`, C8) |
| Job environment with `SET_LIB_PATH=true` | `LD_LIBRARY_PATH=/tmp/sge-aix/lib/lx-amd64`, `LIBPATH` unset (C9) |
| OS job ID | `addgrpid` = 138969 = the job's PGID (AIX process-group tracking) |
| `qmod -sj` / `qmod -usj` / `qdel` | All 3 processes in the group stopped (`T`), resumed, then killed; none left |
| `qacct` for a job allocating 300 MB | `failed 0`, `exit_status 0`, `ru_wallclock 12`, `maxvmem 309.594M` (C2 + C3). Before C3 the value was 0 (F1) |
| `ibm-loadsensor` on Linux (S1–S3) | Prints `begin`, `load_*`, `mem_*`, `swap_*`, `virtual_*` and `end` |

### 6.4 AIX code path compared with the native Linux code (same host, same moment)

| Value | Native `LINUXAMD64` | AIX path `AIX51_ON_X86_64` | Comment |
|---|---|---|---|
| `load_short/medium/long` | 0.46 / 0.64 / 0.56 | 0.46 / 0.64 / 0.56 | Identical |
| `num_proc`, `mem_total`, `swap_total` | 2, 7559.80M, 0 | 2, 7559.80M, 0 | Identical |
| `mem_free` | 6075.97M | 5915.94M | Native uses `MemFree+Buffers+Cached`; the translation uses `MemAvailable` (comment in C5) |
| `maxvmem` (300 MB job) | 309.594M | 309.594M | Identical |
| `fstype /` | `58465342` (hex magic) | `xfs` | The translation keeps AIX's name output. Installer checks only for `nfs`/`nfs4`, which both produce for NFS |

### 6.5 Runtime: CSP + Java 21 + hwloc demo cluster (`/opt/sge-rocky9`, ports 6464/6465/6466)

Build: `aimk -aix-on-linux -no-dump -spool-berkeleydb`, clean, 0 errors (core, Java, JNI, GUI installer, qmon, rsh, qmake, qtcsh). Compile flags for the AIX path: `-DAIX -DAIX51 -DSECURE -DLOAD_OPENSSL -DPLPA`.

| Test | Result |
|---|---|
| `inst_sge -m -x -csp -auto`, then `-add-jmx` | `security_mode csp`, `jvm_threads 1`, daemons running |
| CSP certificates | `sha256WithRSAEncryption`, 2048-bit RSA (O9) |
| `qhost`, `qstat -f`, `qsub`, `qacct` over CSP (TLS 1.2, OpenSSL 3.5) | All work; `qacct`: `exit_status 0`, `maxvmem 159.594M` for a 150 MB job |
| `ldd sge_shepherd` | `libssl.so.3`, `libcrypto.so.3`, `libhwloc.so.15` |
| `loadcheck -cb` | "built-in core binding functionality", 1 socket, 1 core, 2 threads, `Topology: SCTT` (matches `lstopo`) |
| `qhost -F` | `m_topology=SCTT`, `m_socket=1`, `m_core=1`, `m_thread=2` (were `NONE`/0 before) |
| `qsub -binding linear:1` | `config: binding=explicit:0,0:Sctt`, shepherd trace "binding done", `qstat -j`: `binding 1: Sctt` |
| JMX (Java 21 JVM inside `sge_qmaster`) | Listening on 6466. A JMX client connected through the rewritten connector/authenticator (J7) and saw the Grid Engine MBean `gridengine:type=JGDI,sessionId=<n>` with 280 operations. Wrong credentials were rejected |
| JGDI data through JMX | **Not working yet.** Reading `ClusterQueueList` as a non-Unix user fails in the C GDI layer (`sge_getpwnam_r failed`), as expected. As user `rocky` the call did not return within 60 s in CSP mode (JGDI in CSP mode also needs a user keystore, which wasn't set up). `qconf -kt jvm` / `-at jvm` restarted the JVM thread cleanly; the rest of qmaster was unaffected |
| `sgepasswd` | Builds and starts (OpenSSL 3 legacy provider); not exercised further (Windows hosts only) |

### 6.6 GUI (Xvfb and TigerVNC on the server, screenshots in `transformation_screenshots/`)

| Test | Result |
|---|---|
| `qmon` main window and Job Control (01, 03) | Opens against the CSP cluster; running jobs `demo_job`, `demo_job2` listed with owner, state and queue |
| `qmon` Cluster Queue Control (06) | `all.q`, CQLOAD 0.17, 2 slots |
| `qmon` before the font fix (02) | Labels drawn as empty boxes (G1) |
| Java GUI installer `start_gui_installer` on Java 21 (04, 05) | Welcome, license and component panels work; Java detection accepts JDK 21 (J10). Not run to completion, because it would reinstall the running cluster |
| TigerVNC `Xvnc` with the system font path | `qmon` renders correctly |

## 7. Limitations

| Item | Status |
|---|---|
| Building on real AIX | Not possible here. The AIX code is shown to be unchanged (§6.1), but it was not compiled or run on AIX |
| `cpu` load value on the AIX path | Not reported, matching AIX (F4) |
| I/O usage (`io`) on the AIX path | 0, matching AIX. The AIX collector has no I/O counters |
| CSP protocol change | Ciphers are now TLS 1.2 `HIGH` instead of RC4-MD5/NULL-MD5 (O4, O5). Hosts running an old OpenSSL 0.9.8 build can't join a CSP cluster built this way |
| JGDI over JMX in CSP mode | Not working yet (§6.5) |
| JMX authentication | `GridwareConfig` (default) needs the `utilbin/<arch>/authuser` helper for Unix passwords, and its source isn't in this tree. **The demo cluster uses `TestConfig`, which accepts any user** (`management.properties`; installed copy in `~/sge-port-backup/management.properties.installed`). Don't use this outside a demo |
| Java security APIs | `TaskThreadFactory` (GUI installer) calls `System.getSecurityManager()`, deprecated for removal in Java 17+. Works on Java 21 |
| Hadoop integration (`herd`) | Not built; needs Hadoop 0.20.203 jars (J9) |
| Core binding on this test host | 1 socket, 1 core with 2 threads: binding one core always gives CPUs 0-1, so the binding mask can't be told apart from "unbound" here. The mapping logic is the PLPA one; test on a multi-core host before relying on it |
| sgepasswd | Builds; only used for Windows execution hosts, not tested |
| GUI installer | Started and stepped through the first panels only |
| `-crypto` build option | `sge_security.c` (`-DCRYPTO`) still uses the OpenSSL 0.9.8 `EVP_CIPHER_CTX` API; not part of the default build, not ported |
| Berkeley DB RPC spooling server | Not available with Berkeley DB 5.3 (R10) |
| Job tracking | The AIX path tracks jobs by process group, as on AIX. A process that calls `setsid()`/`setpgid()` leaves the group and isn't counted. The native Linux build tracks by supplementary GID, which can't be escaped this way |

## 8. Reusable checklist for other AIX applications

1. List the compiler-macro guards (`_AIX`, `__xlC__`) and the application's own AIX macros. Keep them apart, as in §2.1.
2. Translate the toolchain: `xlc_r` → `gcc -pthread`; `-brtl`, `-bbigtoc` and `-bmaxdata` → none; export files and `-bM:SRE` → `-shared -fPIC`, optionally `-Wl,--version-script`; `LIBPATH` → `LD_LIBRARY_PATH` or `-Wl,-rpath`; `-D_LARGE_FILES` → `-D_FILE_OFFSET_BITS=64`; `_ALL_SOURCE` → `_GNU_SOURCE`.
3. Build with `make -k` and translate the AIX-only interfaces the compiler reports. Common ones: `getprocs`/`procinfo.h` → `/proc/<pid>/stat`; `libperfstat` → `/proc/stat`, `/proc/meminfo`, `/proc/loadavg`; `nlist` and `/dev/kmem` → `/proc`; `statvfs.f_basetype` → `/proc/self/mounts`; `odm_*`, `lsattr` → sysfs or `/etc`; `/dev/ptc` → `posix_openpt()`; `struct hostent_data` `gethostbyname_r` → the glibc 6-argument form or `getaddrinfo`.
4. Review code that compiles but behaves differently: device paths, environment variable names, signal and `wait` semantics, `errno` workarounds, big-endian assumptions in binary files and network data (POWER vs x86_64), and `char` signedness.
5. Translate shell scripts: ksh `cmd | read` → bash-safe forms; `svmon`, `lsdev`, `lsattr`, `oslevel` → `/proc`, `lscpu`, `/etc/os-release`; `/etc/rc` and `mkssys` → systemd units.
6. Run the application, compare against a known Linux baseline, and keep the AIX path unchanged so it can be checked as in §6.1.
7. Replace discontinued libraries with a thin compatibility layer that keeps the old API (PLPA → hwloc, §4.8) instead of editing every caller; with dlopen-based libraries (OpenSSL in commlib, §4.6) map removed functions to small compat functions on the same function pointers.
8. Treat build tools and runtimes as part of the port: Java source levels, removed JDK tools (`javah`) and APIs (`Pack200`, JDK-internal `sun.*`), removed JVM options (`-d64`), and crypto defaults (MD5, 1024-bit keys, RC4) that newer libraries reject.

## 9. GUI demo guide

The demo cluster `/opt/sge-rocky9` was built from the transformed AIX code path. It runs in CSP mode (OpenSSL 3), with core binding (hwloc) and the qmaster JMX server (Java 21).

### 9.1 Option A: SSH X11 forwarding (needs an X server on the laptop: XQuartz on macOS, MobaXterm or VcXsrv on Windows, any Linux desktop)

```sh
ssh -X rocky@<server>            # sshd on the server already has X11Forwarding yes
source /opt/sge-rocky9/default/common/settings.sh
qmon &                           # Motif GUI
```

The fonts then come from the laptop's X server; if labels show as boxes there, use option B.

### 9.2 Option B: VNC (fonts and GUI fully on the server)

```sh
vncpasswd                        # once, choose a VNC password
~/gui-demo/start_vnc_demo.sh     # Xvnc on :1 (localhost only) + xterm + qmon
# on the laptop:
ssh -L 5901:localhost:5901 rocky@<server>     # then connect a VNC viewer to localhost:5901
~/gui-demo/start_vnc_demo.sh stop             # afterwards
```

There's no window manager in this session, so windows can't be dragged; everything else works.

### 9.3 Demo script

1. **qmon → Job Control** (first toolbar button): submit from the xterm and watch the jobs:
   ```sh
   qsub -binding linear:1 -N demo_job -b y /bin/sleep 120
   qsub -N demo_job2 -b y /bin/sleep 120
   ```
   Running Jobs tab → Refresh. Suspend / Resume / Delete from the buttons.
2. **qmon → Cluster Queue Control** (second toolbar button, screenshot 06): queue `all.q` with CQLOAD from the translated AIX `perfstat` collectors. Other dialogs weren't checked one by one.
3. **Command line in the same session:** `qhost -F | grep m_` (topology through hwloc), `qstat -j <id> | grep binding`, `qacct -j demo_job`.
4. **CSP:** `openssl x509 -in /opt/sge-rocky9/default/common/sgeCA/certs/cert.pem -noout -text | grep -E "Signature|Public-Key"`.
5. **Java 21 JMX:** `jconsole <server>:6466` (any user/password in the demo configuration) → MBeans tab shows the `gridengine` JGDI MBean and the JVM's memory/threads, served by the Java 21 JVM inside `sge_qmaster`. Don't invoke JGDI operations in the demo; they don't return in CSP mode yet (§6.5).
6. **GUI installer (Java 21):** `cd /opt/sge-rocky9 && ./start_gui_installer` and page through the first panels. Quit before "Install", because the cluster is already installed.
