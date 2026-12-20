@echo off
REM Compiles everything and runs the full test suite.
cd /d "%~dp0"
where javac >nul 2>&1 || (echo javac not found. Install a JDK 17+ from https://adoptium.net & exit /b 1)
if exist build rmdir /s /q build
mkdir build\main build\test
javac --release 17 -d build\main src\main\java\prismly\*.java || exit /b 1
javac --release 17 -cp build\main -d build\test src\test\java\prismly\*.java || exit /b 1
java -cp build\main;build\test prismly.TestRunner build\test %1
