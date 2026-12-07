@echo off
setlocal
cd /d "%~dp0"

set "JAR=chat-client\target\chat-client-1.0.0-SNAPSHOT.jar"
if not exist "%JAR%" (
    echo Client JAR not found. Building with Maven...
    call mvn -f chat-client\pom.xml -q -DskipTests package
    if errorlevel 1 exit /b 1
)

java -jar "%JAR%"
