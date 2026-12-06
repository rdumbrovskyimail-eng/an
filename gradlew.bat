@if "%DEBUG%"=="" @echo off
setlocal

set "GRADLE_VERSION=9.9.3"
set "GRADLE_DIST_URL=https://services.gradle.org/distributions/gradle-%GRADLE_VERSION%-bin.zip"
set "GRADLE_DIST_SHA256=4f2135b741f272acc88c168a52202a0a63fceee0cd61ee753da79694cd2b1e4b"

set "APP_HOME=%~dp0"
set "WRAPPER_JAR=%APP_HOME%gradle\wrapper\gradle-wrapper.jar"

@rem Определяем java.exe
if defined JAVA_HOME goto checkJavaHome
for %%I in (java.exe) do set "JAVA_EXE=%%~$PATH:I"
if not defined JAVA_EXE goto noJava
goto javaReady

:checkJavaHome
set "CLEAN_JAVA_HOME=%JAVA_HOME:"=%"
set "JAVA_EXE=%CLEAN_JAVA_HOME%\bin\java.exe"
if exist "%JAVA_EXE%" goto javaReady
echo Error: JAVA_HOME is set to an invalid directory: "%JAVA_HOME%" 1>&2
exit /b 1

:noJava
echo Error: JAVA_HOME is not set and no 'java.exe' command could be found in PATH. 1>&2
exit /b 1

:javaReady
@rem 1. Классический режим, если gradle-wrapper.jar присутствует в репозитории
if not exist "%WRAPPER_JAR%" goto checkSystemGradle
"%JAVA_EXE%" %JAVA_OPTS% %GRADLE_OPTS% "-Dorg.gradle.appname=gradlew" -jar "%WRAPPER_JAR%" %*
exit /b %ERRORLEVEL%

:checkSystemGradle
@rem 2. Режим без JAR: используем установленный gradle из PATH
set "SYSTEM_GRADLE="
for %%E in (gradle.bat gradle.cmd gradle.exe) do (
    if not defined SYSTEM_GRADLE set "SYSTEM_GRADLE=%%~$PATH:E"
)
if not defined SYSTEM_GRADLE goto bootstrapGradle
call "%SYSTEM_GRADLE%" %*
exit /b %ERRORLEVEL%

:bootstrapGradle
@rem 3. Автономный bootstrap Gradle 9.9.3 с проверкой SHA-256 (без JAR в репозитории)
set "USER_GRADLE_HOME=%GRADLE_USER_HOME%"
if not defined USER_GRADLE_HOME set "USER_GRADLE_HOME=%USERPROFILE%\.gradle"

set "CACHE_ROOT=%USER_GRADLE_HOME%\bootstrap\%GRADLE_VERSION%"
set "GRADLE_BIN=%CACHE_ROOT%\gradle-%GRADLE_VERSION%\bin\gradle.bat"
set "OK_MARKER=%CACHE_ROOT%\.verified.ok"
set "ZIP_TMP=%CACHE_ROOT%\gradle-%GRADLE_VERSION%-bin.zip.part"
set "ZIP_FINAL=%CACHE_ROOT%\gradle-%GRADLE_VERSION%-bin.zip"

if exist "%GRADLE_BIN%" if exist "%OK_MARKER%" goto runBootstrapped

if not exist "%CACHE_ROOT%" mkdir "%CACHE_ROOT%"
if errorlevel 1 (
    echo Error: Failed to create cache directory "%CACHE_ROOT%". 1>&2
    exit /b 1
)

echo Bootstrapping Gradle %GRADLE_VERSION% (no gradle-wrapper.jar in repository)... 1>&2

powershell -NoProfile -ExecutionPolicy Bypass -Command "$ProgressPreference='SilentlyContinue'; $ErrorActionPreference='Stop'; [Net.ServicePointManager]::SecurityProtocol=[Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12; $u=$env:GRADLE_DIST_URL; $p=$env:ZIP_TMP; $z=$env:ZIP_FINAL; $d=$env:CACHE_ROOT; $e=$env:GRADLE_DIST_SHA256; Invoke-WebRequest -Uri $u -OutFile $p -UseBasicParsing; $a=(Get-FileHash -Path $p -Algorithm SHA256).Hash.ToLowerInvariant(); if($a -ne $e){throw ('SHA-256 mismatch: expected '+$e+' got '+$a)}; $x=Join-Path $d ('gradle-'+$env:GRADLE_VERSION); if(Test-Path $x){Remove-Item -Recurse -Force $x}; Move-Item -Force $p $z; Expand-Archive -Path $z -DestinationPath $d -Force; Remove-Item -Force -ErrorAction SilentlyContinue $z; New-Item -ItemType File -Path $env:OK_MARKER -Force | Out-Null"

if errorlevel 1 (
    if exist "%ZIP_TMP%" del /f /q "%ZIP_TMP%" >nul 2>&1
    if exist "%ZIP_FINAL%" del /f /q "%ZIP_FINAL%" >nul 2>&1
    echo Error: Failed to download, verify, or extract Gradle %GRADLE_VERSION%. 1>&2
    exit /b 1
)

:runBootstrapped
if not exist "%GRADLE_BIN%" (
    echo Error: Bootstrapped gradle.bat not found at "%GRADLE_BIN%". 1>&2
    exit /b 1
)
call "%GRADLE_BIN%" %*
exit /b %ERRORLEVEL%