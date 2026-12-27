@echo off
rem Koyrer sjekken og lagrar rapporten i same mappe. Krev ikkje elevert tilgang.
cd /d "%~dp0"
TryggUSB-sjekk.exe "%~dp0sjekk-rapport.txt"
echo.
pause
