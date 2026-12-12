@echo off
rem Stops Equinox started with "start.cmd -d".
setlocal
cd /d "%~dp0"
set "PIDFILE=var\equinox.pid"
if not exist "%PIDFILE%" goto notrunning
set /p PID=<"%PIDFILE%"
tasklist /fi "PID eq %PID%" /fi "IMAGENAME eq cmd.exe" /nh 2>nul | find " %PID% " >nul || goto notrunning

rem /T: also the java child process. /F is needed: a process without a window ignores a normal close request.
taskkill /pid %PID% /t /f >nul
del "%PIDFILE%"
echo Equinox stopped
exit /b 0

:notrunning
echo Equinox is not running
if exist "%PIDFILE%" del "%PIDFILE%"
exit /b 1
