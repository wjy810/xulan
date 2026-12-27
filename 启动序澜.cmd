@echo off
setlocal
chcp.com 65001 >nul
pushd "%~dp0"
if errorlevel 1 exit /b 1
python -X utf8 scripts\dev.py start --reuse --open
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%
