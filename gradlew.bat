@echo off
if exist "%~dp0gradle\wrapper\gradle-wrapper.jar" (
  java -Xmx2048m -jar "%~dp0gradle\wrapper\gradle-wrapper.jar" %*
) else (
  gradle %*
)
