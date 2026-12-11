@echo off
REM Updates data\betterworkspace\tm-aoi-index.csv, the bundled index "Find HOT TM projects" uses:
REM adds HOT TM projects published since the last update and drops ones that are no longer public.
REM Run it before each release, then build.bat. Only new projects are fetched, so it's usually quick.
REM Needs a JDK 17+ (the same one build.bat uses) and lib\josm-tested.jar (for its JSON library).

if not exist lib\josm-tested.jar (
    echo lib\josm-tested.jar not found. Download it from https://josm.openstreetmap.de/josm-tested.jar
    exit /b 1
)

REM Use the java next to javac: a plain "java" on PATH can be an old Java 8 that can't run this.
set "JAVA_EXE=java"
for /f "delims=" %%J in ('where javac 2^>nul') do (
    set "JAVA_EXE=%%~dpJjava.exe"
    goto :run
)
:run
"%JAVA_EXE%" -cp lib\josm-tested.jar tools\UpdateTmAoiIndex.java data\betterworkspace\tm-aoi-index.csv %*
