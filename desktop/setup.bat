@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo === RadioFill DL: установка / обновление ===
echo.

set "PY="
where py >nul 2>nul && set "PY=py -3"
if not defined PY set "PY=python"

%PY% -c "import sys; sys.exit(0 if sys.version_info >= (3, 10) else 1)" >nul 2>nul
if errorlevel 1 (
  echo Не найден Python 3.10 или новее.
  echo Установите его с https://www.python.org/downloads/ и отметьте "Add python.exe to PATH".
  goto :err
)

%PY% -c "import sys; p = sys.base_prefix + sys.executable; sys.exit(1 if 'WindowsApps' in p else 0)"
if errorlevel 1 (
  echo ВНИМАНИЕ: найден Python из Microsoft Store.
  echo С ним интерфейс программы может не запуститься.
  echo Рекомендуется установить Python с https://www.python.org/downloads/
  echo затем удалить папку .venv и запустить setup.bat заново.
  echo.
  choice /c YN /m "Продолжить с этим Python всё равно"
  if errorlevel 2 exit /b 1
)

if not exist .venv\Scripts\python.exe (
  echo Создаю виртуальное окружение .venv ...
  %PY% -m venv .venv || goto :err
)
call .venv\Scripts\activate.bat
python -m pip install --upgrade pip
python -m pip install --upgrade -r requirements.txt || goto :err
echo.
echo Интеграция с Windows (системная панель мультимедиа) ...
python -m pip install --upgrade -r requirements-windows.txt || echo Не удалось установить пакеты winrt - медиаклавиши всё равно будут работать.
python -m pip install --upgrade -r requirements-vocals.txt || echo Не удалось установить numpy/PyAV - режим «За голосом» скачает их сам при первом включении.
python scripts\get_libmpv.py
echo.
echo Компоненты YouTube (yt-dlp, Deno) ...
python -m app.youtube.deps
echo.
echo Проверка окружения:
python scripts\diagnose.py
echo.
echo Готово. Запуск программы: run.bat
pause
exit /b 0

:err
echo.
echo Установка не завершена. Пришлите скриншот этого окна.
pause
exit /b 1
