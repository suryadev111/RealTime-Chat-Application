@echo off
setlocal
cd /d "%~dp0"

set "JAR=target\chat-app-1.0.0-SNAPSHOT.jar"
if not exist "%JAR%" (
    echo Server JAR not found. Building with Maven...
    call mvn -q -DskipTests package
    if errorlevel 1 exit /b 1
)

java -jar "%JAR%"
