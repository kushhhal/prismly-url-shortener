@echo off
REM Compiles and starts Prismly. Needs a JDK 17 or newer.
cd /d "%~dp0"
where javac >nul 2>&1 || (echo javac not found. Install a JDK 17+ from https://adoptium.net & exit /b 1)
if not exist build\main mkdir build\main
javac --release 17 -d build\main src\main\java\prismly\*.java || exit /b 1
java -cp build\main prismly.Main
