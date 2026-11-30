# NIDUVIA para Windows 11

Cliente nativo 1.0.2, C# y .NET 10. El instalador incluye el runtime y no requiere instalar .NET en el equipo familiar. La interfaz usa el azul `#3157d5` de Cloudata.

## Instalar y vincular

1. Crear una cuenta **estándar de Windows** para el menor, distinta de la cuenta administradora. Iniciar sesión una vez en esa cuenta.
2. Ejecutar `Niduvia-Setup-1.0.2-win-x64.exe` desde una cuenta administradora. Al finalizar, abrir el asistente NIDUVIA. Si el instalador 1.0.0 se detuvo con el código 1639, cierra esa ventana y ejecuta el nuevo instalador encima de la instalación parcial.
3. En `https://family.cloudata.solutions/niduvia`, crear el perfil del menor y obtener un código para Windows.
4. En el asistente, seleccionar expresamente la cuenta Windows del menor, confirmar la elección e introducir el código. No hay una cuenta preseleccionada y se rechazan cuentas administradoras o sin permisos verificables. Si acabas de crear la cuenta, pulsa **Actualizar cuentas y estado**. Los controles no se activan antes de vincular.
5. Iniciar sesión en la cuenta del menor. Aparecerá el icono de NIDUVIA con el tiempo disponible y la opción de solicitar tiempo adicional.

El panel muestra última conexión, permisos e identificación de la versión aplicada. Un cambio guardado en el panel puede tardar hasta aproximadamente 25 segundos en sincronizarse; sin Internet se mantienen las últimas reglas locales.

## Funciones implementadas

- Servicio Windows `Niduvia`, ejecutado como LocalSystem, con recuperación automática.
- Cuenta del menor vinculada mediante SID. Las restricciones de aplicaciones y sesión se aplican únicamente a esa cuenta.
- Acompañante visible en la sesión del menor, reiniciado por el servicio si deja de reportar actividad.
- Medición de uso de la aplicación en primer plano mientras la sesión está desbloqueada, incluyendo vídeo o lectura sin teclado y excluyendo pantallas del sistema.
- Límites diarios y por aplicación, pausa remota y horario nocturno. Al agotar el tiempo se avisa durante 15 segundos y luego se bloquea la sesión de Windows.
- Restricciones de ejecutables, aplicación de reglas recibidas, solicitudes de tiempo adicional y reportes de aplicaciones observadas.
- Cola durable con identificadores idempotentes. Los eventos confirmados se eliminan de la cola; el uso ya contabilizado no se suma dos veces al reiniciar.
- Reintento automático tras timeouts; un lote de actividad rechazado no impide recibir nuevas reglas. Los eventos rechazados se conservan separados y se muestran en el diagnóstico local.
- Duraciones divididas al cruzar la medianoche local y bonos con caducidad absoluta, incluso si cambia la zona horaria y el equipo queda sin conexión.
- Filtrado de dominios exactos mediante un bloque identificable en `hosts`, con precedencia de la lista permitida. SafeSearch de Google/Bing y modo restringido de YouTube mediante sus destinos DNS.
- Estado protegido con DPAPI de máquina y ACL restringida a SYSTEM y Administradores en `%ProgramData%\Niduvia`. El usuario infantil no recibe el token de API.
- Comunicación local por named pipe que comprueba SID, privilegios de administrador y ruta del ejecutable; solo el administrador puede vincular o desvincular.
- Desinstalación administrada que retira únicamente el bloque de hosts de NIDUVIA y sus credenciales locales.
- Escritura atómica de hosts, preservación de comentarios y entradas externas, detección de conflictos y reintento periódico si falla la resolución de SafeSearch.

## Alcance de protección

El filtrado con `hosts` es una protección básica de dominios exactos. No inspecciona HTTPS, no reconoce todos los subdominios y puede ser evadido por VPN, proxies, acceso por IP o cambios de red. Las categorías complementan las reglas con las listas de dominios resueltas por el servidor; no constituyen una clasificación de toda la web. No se capturan mensajes, contraseñas, pulsaciones, audio ni vídeo.

El archivo hosts es global a Windows. Por eso NIDUVIA aplica ese filtro únicamente mientras está activa la cuenta infantil y no hay otra sesión de usuario activa. Al cambiar a una cuenta adulta se retiran esas reglas; el panel informa `hosts_filter=false`. Los límites de aplicaciones siguen siendo específicos de la cuenta infantil.

El servicio y su acompañante no son un controlador de seguridad del kernel. Un administrador puede desinstalarlos o modificarlos; una cuenta infantil con privilegios administrativos no es un entorno de protección válido. El cliente no tiene ubicación GPS ni seguimiento de llamadas. No se promete equivalencia con todos los mecanismos de productos comerciales consolidados.

## Compilar y probar

En Windows, desde la raíz del repositorio:

```powershell
.\clients\windows\bootstrap-tools.ps1
.\clients\windows\build.ps1
```

Las herramientas se descargan en `.tools`, ignorado por Git. El archivo NSIS se valida contra su SHA256 publicado antes de ejecutarlo. También se pueden suministrar `-Dotnet` y `-MakeNsis` a `build.ps1` si ya se dispone de las herramientas.

La compilación ejecuta pruebas de límites, horarios, cambio de día, exclusiones de dominios, serialización, timeouts HTTP, recuperación del contador/cola y limpieza. Produce `artifacts/windows/Niduvia-Setup-1.0.2-win-x64.exe`, `SHA256SUMS.txt` y `artifact.json`. El workflow de GitHub Actions incluye instalación, arranque, diagnóstico por canal local, reinstalación y desinstalación del servicio en una máquina Windows de ensayo.

Para comprobar la comunicación con un servicio ya instalado sin abrir el asistente, ejecutar `Niduvia.exe --diagnostics` desde una consola administradora. Devuelve un estado JSON sin credenciales y un código de salida 0 si el servicio responde, 1 si falla. La [matriz de auditoría](AUDIT.md) separa las pruebas automatizadas de las verificaciones pendientes en equipos familiares.

El instalador generado para el piloto **no tiene firma Authenticode**. La firma comercial y las pruebas de instalación, actualización, suspensión, reinicio y desinstalación en una máquina de ensayo forman parte de la validación de distribución. La compilación y las pruebas de lógica no prueban por sí solas la aplicación real de controles en todas las ediciones/configuraciones de Windows.

## Referencias de implementación

- [Servicios Windows en .NET](https://learn.microsoft.com/dotnet/core/extensions/windows-service)
- [WTSQueryUserToken](https://learn.microsoft.com/windows/win32/api/wtsapi32/nf-wtsapi32-wtsqueryusertoken)
- [CreateProcessAsUser](https://learn.microsoft.com/windows/win32/api/processthreadsapi/nf-processthreadsapi-createprocessasuserw)
- [NSIS](https://nsis.sourceforge.io/Download)
- [Datos de versiones y hashes NSIS](https://nsis-dev.github.io/release-data/versions.json)
