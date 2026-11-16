@echo off
cd /d "%~dp0.."
python tools\monitor.py %*
if errorlevel 1 pause
