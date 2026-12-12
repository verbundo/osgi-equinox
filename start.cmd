@echo off
rem Usage: start.cmd        run in foreground with local console
rem        start.cmd -d     run detached (no window); connect with: ssh -p 2222 localhost; stop with stop.cmd
rem Java: the java in PATH, or set EQUINOX_JAVA_HOME to a JDK 25 folder (for example an unzipped Temurin JDK).
setlocal
cd /d "%~dp0"
set "PIDFILE=var\equinox.pid"
rem The SSH console keeps its host key and authorized_keys here (not in git)
if not exist configuration\ssh mkdir configuration\ssh
rem Runtime output (not in git): equinox.out, equinox.pid, recordings\, logs\
if not exist var\logs mkdir var\logs
rem The IBM MQ client writes its log to the current folder unless told otherwise
set "SYSPROPS=-Dcom.ibm.msg.client.commonservices.log.outputName=var/logs/mqjms.log"
if defined EQUINOX_JAVA_HOME set "PATH=%EQUINOX_JAVA_HOME%\bin;%PATH%"

set "LAUNCHER="
for %%f in (plugins\org.eclipse.equinox.launcher_*.jar) do set "LAUNCHER=%%f"
if not defined LAUNCHER (
  echo No Equinox launcher in plugins\: run "java Bootstrap.java" first
  exit /b 1
)

rem Java 25 or newer: "java -fullversion" prints: openjdk full version "25.0.1+8-LTS"
set "JV="
for /f tokens^=2^ delims^=^" %%v in ('java -fullversion 2^>^&1') do set "JV=%%v"
if not defined JV (
  echo Java not found: put a JDK 25 bin folder in PATH, or set EQUINOX_JAVA_HOME
  exit /b 1
)
for /f "delims=.+-" %%m in ("%JV%") do set "JMAJOR=%%m"
if %JMAJOR% LSS 25 (
  echo Java 25 or newer is needed, found %JV%: put a JDK 25 bin folder first in PATH, or set EQUINOX_JAVA_HOME
  exit /b 1
)

if /i not "%~1"=="-d" (
  java %SYSPROPS% -jar "%LAUNCHER%" -configuration configuration -console %*
  exit /b
)

if exist "%PIDFILE%" (
  set /p RUNNING=<"%PIDFILE%"
  call :alive
  if not errorlevel 1 (
    call echo Equinox already running ^(pid %%RUNNING%%^)
    exit /b 1
  )
)

rem Arguments after -d go to Equinox
set "EXTRA="
:args
shift
if "%~1"=="" goto started
set "EXTRA=%EXTRA% %1"
goto args
:started

rem A hidden cmd.exe runs java with its output in var\equinox.out; its pid goes to var\equinox.pid, and
rem stop.cmd ends it with its child java. --nointeractive: no shell on stdin, so Gogo does not stop the framework.
set "EQ_ARGS=/d /c java %SYSPROPS% -Dgosh.args=--nointeractive -jar %LAUNCHER% -configuration configuration%EXTRA% < NUL > var\equinox.out 2>&1"
set "PID="
for /f %%p in ('powershell -NoProfile -NonInteractive -Command "(Start-Process -FilePath $env:ComSpec -ArgumentList $env:EQ_ARGS -WorkingDirectory $PWD -WindowStyle Hidden -PassThru).Id"') do set "PID=%%p"
if not defined PID (
  echo Could not start Equinox
  exit /b 1
)
>"%PIDFILE%" echo %PID%
echo Equinox started (pid %PID%), output in var\equinox.out
echo Connect: ssh -p 2222 localhost
exit /b 0

:alive
tasklist /fi "PID eq %RUNNING%" /fi "IMAGENAME eq cmd.exe" /nh 2>nul | find " %RUNNING% " >nul
exit /b
