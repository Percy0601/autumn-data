@echo off
rem ===========================================================================
rem  GraalVM Native Image -- build the "using" sample (autumn-data-using)
rem
rem  Same as the README command:
rem    mvn -Pnative package -pl autumn-data-jdbc-spring-boot-starter-using -am -DskipTests
rem  plus the two resources native-image likes to ignore:
rem    - host JVM heap (-Xmx) : 75 percent of physical RAM, capped at 32g
rem                             (16 GB machine -> 12g, 48 GB machine -> 32g)
rem    - build parallelism    : half of the logical processors, minimum 2
rem
rem  Usage:
rem    build-native.bat                build with auto-detected heap / parallelism
rem    build-native.bat --check-only   only verify the toolchain, build nothing
rem    build-native.bat --run-after    build, then run the image in this console
rem    build-native.bat --force-update add -U to Maven
rem    build-native.bat --help
rem
rem  Environment (all optional):
rem    NATIVE_IMAGE_XMX          override the heap, e.g. 12g / 24g / 32g
rem    NATIVE_IMAGE_PARALLELISM  override the threads, e.g. 2 (coolest)
rem    MODULE                    module to build
rem                              (default autumn-data-jdbc-spring-boot-starter-using)
rem    CHECK_ONLY=1              1 = toolchain check only
rem    RUN_AFTER=1               1 = run the image after a successful build
rem    FORCE_UPDATE=1            1 = add -U to Maven
rem    GRAALVM_HOME / JAVA_HOME  GraalVM containing bin\native-image.cmd
rem
rem  Prerequisites:
rem    - GraalVM JDK 25 with the native-image component
rem    - Maven 3.9+ on PATH
rem    - Visual Studio 2022 C++ build tools; run "vcvars64.bat" first, otherwise
rem      native-image reports "Failed to automatically set up Windows build environment"
rem ===========================================================================
setlocal EnableExtensions EnableDelayedExpansion

cd /d "%~dp0.."

if not defined MODULE set "MODULE=autumn-data-jdbc-spring-boot-starter-using"
set "IMAGE_NAME=autumn-data-using"

rem ---- command line --------------------------------------------------------
:parse_args
if "%~1"=="" goto args_done
if /i "%~1"=="--check-only" set "CHECK_ONLY=1"
if /i "%~1"=="--run-after" set "RUN_AFTER=1"
if /i "%~1"=="--force-update" set "FORCE_UPDATE=1"
if /i "%~1"=="--help" goto usage
if /i "%~1"=="-h" goto usage
shift
goto parse_args
:args_done

rem ---- physical RAM in GB (PowerShell first, wmic as fallback) -------------
set "PS_EXE=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
if not exist "%PS_EXE%" set "PS_EXE=powershell.exe"

set "RAM_GB="
if not defined TEMP set "TEMP=%SystemRoot%\Temp"
set "TMP_OUT=%TEMP%\autumn-native-ram-%RANDOM%%RANDOM%.txt"
"%PS_EXE%" -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command "[int][math]::Round((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1GB)" > "%TMP_OUT%" 2>nul
if exist "%TMP_OUT%" set /p RAM_GB=<"%TMP_OUT%"
del "%TMP_OUT%" >nul 2>&1

rem anything that is not a plain number is thrown away
if defined RAM_GB for /f "delims=0123456789" %%x in ("!RAM_GB!") do set "RAM_GB="

if not defined RAM_GB (
    set "RAM_BYTES="
    for /f "tokens=2 delims==" %%m in ('wmic ComputerSystem get TotalPhysicalMemory /value 2^>nul ^| find "="') do set "RAM_BYTES=%%m"
    rem approximate: drop the last 9 digits, 1 GB ~ 1e9 bytes
    if defined RAM_BYTES set "RAM_GB=!RAM_BYTES:~0,-9!"
)
if not defined RAM_GB (
    echo WARNING: could not read physical memory, assuming 16 GB
    set "RAM_GB=16"
)

set "CPU_COUNT=%NUMBER_OF_PROCESSORS%"
if not defined CPU_COUNT set "CPU_COUNT=4"

rem ---- heap = 75 percent of RAM, capped at 32g, floor 4g -------------------
if not defined NATIVE_IMAGE_XMX (
    set /a "XMX_G=!RAM_GB!*3/4"
    if !XMX_G! GTR 32 set /a "XMX_G=32"
    if !XMX_G! LSS 4 set /a "XMX_G=4"
    set "NATIVE_IMAGE_XMX=!XMX_G!g"
)

rem ---- parallelism = half of the logical processors, minimum 2 -------------
if not defined NATIVE_IMAGE_PARALLELISM (
    set /a "PAR=!CPU_COUNT!/2"
    if !PAR! LSS 2 set /a "PAR=2"
    set "NATIVE_IMAGE_PARALLELISM=!PAR!"
)

rem ---- locate GraalVM ------------------------------------------------------
set "GV_HOME="
call :try_home "%GRAALVM_HOME%"
if not defined GV_HOME call :try_home "%JAVA_HOME%"
if not defined GV_HOME (
    for /f "delims=" %%p in ('where native-image.cmd 2^>nul') do if not defined GV_HOME call :home_from_bin "%%~p"
)
if not defined GV_HOME (
    for /d %%d in (
        "%USERPROFILE%\opt\graalvm*"
        "D:\opt\graalvm*"
        "C:\opt\graalvm*"
        "C:\Program Files\Java\graalvm*"
        "C:\Program Files\graalvm*"
    ) do if not defined GV_HOME call :try_home "%%~fd"
)
if not defined GV_HOME goto no_graalvm

set "JAVA_HOME=%GV_HOME%"
set "GRAALVM_HOME=%GV_HOME%"
set "PATH=%GV_HOME%\bin;%PATH%"

where mvn >nul 2>&1
if errorlevel 1 goto no_maven

rem ---- report the toolchain ------------------------------------------------
set "JAVA_VER="
set "TMP_OUT=%TEMP%\autumn-native-java-%RANDOM%%RANDOM%.txt"
"%JAVA_HOME%\bin\java" -version > "%TMP_OUT%" 2>&1
for /f "tokens=3" %%v in ('findstr /i "version" "%TMP_OUT%"') do if not defined JAVA_VER set "JAVA_VER=%%~v"
del "%TMP_OUT%" >nul 2>&1

echo GraalVM home : %JAVA_HOME%
echo java version : %JAVA_VER%
"%JAVA_HOME%\bin\native-image.cmd" --version 2>nul
call mvn -v 2>&1 | findstr /i "Apache Maven"
echo module       : %MODULE%
echo machine      : %RAM_GB% GB / %CPU_COUNT% logical processors
echo heap/threads : -Xmx%NATIVE_IMAGE_XMX%  parallelism=%NATIVE_IMAGE_PARALLELISM%

if defined JAVA_VER if not "%JAVA_VER:~0,2%"=="25" echo WARNING: this project targets JDK 25, current JDK %JAVA_VER%
where cl >nul 2>&1
if errorlevel 1 (
    echo WARNING: cl.exe not found - run vcvars64.bat or install "VS 2022 Build Tools" with the C++ workload
)

if "%CHECK_ONLY%"=="1" (
    echo CHECK_ONLY=1: toolchain OK, nothing built.
    goto :eof
)

rem ---- build ---------------------------------------------------------------
set "MVN_UPDATE="
if "%FORCE_UPDATE%"=="1" set "MVN_UPDATE=-U"

echo.
echo [1/2] AOT + native-image: %MODULE% (-Xmx%NATIVE_IMAGE_XMX%, parallelism=%NATIVE_IMAGE_PARALLELISM%)
call mvn -B %MVN_UPDATE% -Pnative package -pl "%MODULE%" -am -DskipTests "-Dnative.image.xmx=%NATIVE_IMAGE_XMX%" "-Dnative.image.parallelism=%NATIVE_IMAGE_PARALLELISM%"
if errorlevel 1 goto build_failed

echo.
echo [2/2] artifact
if not exist "%MODULE%\target\%IMAGE_NAME%.exe" goto artifact_missing
for %%f in ("%MODULE%\target\%IMAGE_NAME%.exe") do echo   %%~ff  ^(%%~zf bytes^)
echo   run: cd %MODULE% ^&^& target\%IMAGE_NAME%.exe
echo        (the working directory must be the module, target\sql is copied by the build)

if "%RUN_AFTER%"=="1" (
    echo.
    echo RUN_AFTER=1: starting the image in this console, Ctrl+C to stop
    pushd "%MODULE%"
    "target\%IMAGE_NAME%.exe"
    popd
)
goto :eof

rem ---- helpers -------------------------------------------------------------
:try_home
if "%~1"=="" exit /b
if exist "%~1\bin\native-image.cmd" set "GV_HOME=%~1" & exit /b
exit /b

:home_from_bin
set "NI_DIR=%~dp1"
if "%NI_DIR:~-1%"=="\" set "NI_DIR=%NI_DIR:~0,-1%"
for %%p in ("%NI_DIR%") do call :try_home "%%~dp"
exit /b

rem ---- errors --------------------------------------------------------------
:no_graalvm
echo ERROR: no GraalVM with native-image found. 1>&2
echo   set GRAALVM_HOME=D:\opt\graalvm-community-openjdk-25.0.1+8.1 1>&2
echo   then put %%GRAALVM_HOME%%\bin on PATH (or drop the GraalVM JDK into D:\opt)
exit /b 1

:no_maven
echo ERROR: Maven 3.9+ not found on PATH. 1>&2
exit /b 1

:build_failed
echo ERROR: build failed. 1>&2
exit /b 1

:artifact_missing
echo ERROR: %MODULE%\target\%IMAGE_NAME%.exe not found. 1>&2
exit /b 1

:usage
echo build-native.bat [--check-only] [--run-after] [--force-update]
echo.
echo   NATIVE_IMAGE_XMX          heap, default 75 percent of RAM capped at 32g
echo   NATIVE_IMAGE_PARALLELISM  threads, default half of the logical CPUs
echo   MODULE                    module to build
exit /b 0
