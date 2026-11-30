@echo off
rem Reduz fotos 2x, 4x ou 6x. Duplo clique: reduz as fotos desta pasta.
rem Ou ARRASTE fotos (ou uma pasta) para cima deste arquivo para reduzir so elas.
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0reduzir_fotos.ps1" %*
echo.
pause
