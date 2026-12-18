@echo off
setlocal
pushd "%~dp0" || exit /b 1
python -B -u -X utf8 "%~dp0desk.py"
set "rc=%errorlevel%"
popd
if not "%rc%"=="0" (
    echo See tools\color_match\README.zh-CN.md for the local Python setup.
    pause
)
exit /b %rc%
