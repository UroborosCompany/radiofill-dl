@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
set "PYTHONUTF8=1"
set "PYTHONIOENCODING=utf-8"
echo === RadioFill DL: сборка установщика и портативной версии ===
echo Всё нужное (Python для сборки, библиотеки, libmpv, Deno, FFmpeg, Inno Setup) скачается само.
echo Первый раз это займёт 10-20 минут и около 2 ГБ места на диске; потом — быстрее.
echo.

set "PY="
rem 1) Python, скачанный этим скриптом раньше
for /d %%D in ("tools\python-*") do if exist "%%D\tools\python.exe" set "PY="%%D\tools\python.exe""
rem 2) любой Python 3.10+ (даже из Microsoft Store — им только запускается build.py,
rem    а сама сборка идёт на Python с python.org, который build.py найдёт или скачает)
if not defined PY (
  where py >nul 2>nul && py -3 -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul && set "PY=py -3"
)
if not defined PY (
  python -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul && set "PY=python"
)
rem 3) Python нет совсем — скачать официальный пакет python.org (NuGet) через PowerShell
if not defined PY (
  echo Python не найден — скачиваю Python 3.13 с python.org в папку tools ...
  powershell -NoProfile -ExecutionPolicy Bypass -Command ^
    "$ErrorActionPreference='Stop'; [Net.ServicePointManager]::SecurityProtocol='Tls12';" ^
    "$v=(Invoke-RestMethod https://api.nuget.org/v3-flatcontainer/python/index.json).versions | ?{ $_ -match '^3\.13\.\d+$' } | Sort-Object {[version]$_} | Select-Object -Last 1;" ^
    "New-Item -ItemType Directory -Force tools | Out-Null; $z=\"tools\python-$v.zip\";" ^
    "Invoke-WebRequest \"https://api.nuget.org/v3-flatcontainer/python/$v/python.$v.nupkg\" -OutFile $z;" ^
    "Expand-Archive $z -DestinationPath \"tools\python-$v\" -Force; Remove-Item $z"
  for /d %%D in ("tools\python-*") do if exist "%%D\tools\python.exe" set "PY="%%D\tools\python.exe""
)
if not defined PY (
  echo Не удалось получить Python. Установите Python 3.13 с https://www.python.org/downloads/
  goto :err
)

%PY% scripts\build.py %*
if errorlevel 1 goto :err
echo.
pause
exit /b 0

:err
echo.
echo Сборка не удалась — сообщения выше подскажут причину.
pause
exit /b 1
