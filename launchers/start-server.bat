@echo off
setlocal
cd /d "%~dp0"
if not defined REMOTE_AIME_SERVER_URL set "REMOTE_AIME_SERVER_URL=http://localhost:18765"
java -jar "%~dp0remoteaime-server.jar" %*
if errorlevel 1 pause
