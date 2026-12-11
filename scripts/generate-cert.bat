@echo off
setlocal enabledelayedexpansion

set "EXTRA_HOST=%~1"
set "STORE_PASS=%~2"
if "%STORE_PASS%"=="" set "STORE_PASS=changeit"

set "CERT_DIR=certs"
if not exist "%CERT_DIR%" mkdir "%CERT_DIR%"

set "KEYSTORE=%CERT_DIR%\server.p12"
set "CERT_FILE=%CERT_DIR%\server.crt"
set "SAN=dns:localhost,ip:127.0.0.1"

if not "%EXTRA_HOST%"=="" (
    echo %EXTRA_HOST%| findstr /r "^[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*$" >nul
    if !errorlevel!==0 (
        set "SAN=%SAN%,ip:%EXTRA_HOST%"
    ) else (
        set "SAN=%SAN%,dns:%EXTRA_HOST%"
    )
)

if exist "%KEYSTORE%" del /f /q "%KEYSTORE%"
if exist "%CERT_FILE%" del /f /q "%CERT_FILE%"

keytool -genkeypair ^
  -alias chatserver ^
  -keyalg RSA ^
  -keysize 2048 ^
  -storetype PKCS12 ^
  -keystore "%KEYSTORE%" ^
  -storepass "%STORE_PASS%" ^
  -validity 365 ^
  -dname "CN=localhost, OU=Chat, O=RealTimeChat, L=Local, ST=Local, C=US" ^
  -ext "SAN=%SAN%"

if errorlevel 1 (
    echo Failed to generate keystore. Ensure JDK keytool is on PATH.
    exit /b 1
)

keytool -exportcert ^
  -alias chatserver ^
  -keystore "%KEYSTORE%" ^
  -storepass "%STORE_PASS%" ^
  -rfc ^
  -file "%CERT_FILE%"

if errorlevel 1 (
    echo Failed to export public certificate.
    exit /b 1
)

echo.
echo Generated PKCS12 keystore: %KEYSTORE%
echo Exported public certificate: %CERT_FILE%
echo SAN: %SAN%
echo.
echo Enable in src\main\resources\config.properties:
echo   server.tls.enabled=true
echo   server.tls.keystore=%KEYSTORE:\=/%
echo   server.tls.keystorePassword=%STORE_PASS%
