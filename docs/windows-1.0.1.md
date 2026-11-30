# Niduvia para Windows 1.0.1

Corrige el error 1639 al registrar el servicio en Windows 11. El instalador registra el ejecutable y su argumento directamente en Windows, con la ruta de Program Files entre comillas.

Si el instalador 1.0.0 se detuvo con ese mensaje, ciérralo y ejecuta `Niduvia-Setup-1.0.1-win-x64.exe` como administrador. Al terminar, abre el asistente y vincula la cuenta estándar del menor.

El instalador corresponde al piloto familiar y carece de firma Authenticode.
