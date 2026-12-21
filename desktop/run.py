"""Запуск RadioFill DL из исходников:  python run.py
Этот же файл — точка входа собранной программы «RadioFill DL.exe» (scripts/build.py)."""
import sys

from app.frozen import dispatch

if __name__ == "__main__":
    sys.exit(dispatch())
