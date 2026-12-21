@echo off
chcp 65001 >nul
cd /d "%~dp0"
if exist .venv\Scripts\python.exe (.venv\Scripts\python.exe scripts\diagnose.py) else (python scripts\diagnose.py)
echo.
echo Пришлите файл diagnose.txt из этой папки.
pause
