# Faro de Cloudata para Windows 11

Cliente nativo 1.0.4, C# y .NET 10. La interfaz muestra la marca **FARO** y el nombre **Faro de Cloudata**, con el azul `#3157d5` de Cloudata. El instalador incluye el runtime y no requiere instalar .NET en el equipo familiar.

La actualización desde Niduvia conserva el vínculo y las reglas. El instalador descargable se llama **Faro-Setup-1.0.4-win-x64.exe**. Para mantener la compatibilidad con instalaciones existentes, el ejecutable interno, el identificador del servicio, la carpeta de datos y las rutas del panel conservan sus nombres técnicos anteriores.

## Instalar y vincular

1. Iniciar sesión una vez con la cuenta Windows del menor, estándar o administradora, para que aparezca en el asistente.
2. Ejecutar `Faro-Setup-1.0.4-win-x64.exe` con permisos de administrador. Si Faro de Cloudata o la versión anterior de Niduvia ya está instalado, pulsa **Actualizar** para conservar el vínculo y la configuración. Si el instalador 1.0.0 se detuvo con el código 1639, cierra esa ventana y ejecuta el nuevo instalador encima de la instalación parcial.
3. En `https://family.cloudata.solutions/niduvia`, crear el perfil del menor y obtener un código para Windows.
4. En el asistente, seleccionar expresamente la cuenta Windows del menor, confirmar la elección e introducir el código. Si acabas de crear la cuenta, pulsa **Actualizar cuentas y estado**.

5. Iniciar sesión en la cuenta del menor. Aparecerá el icono de Faro de Cloudata con el tiempo disponible y la opción de solicitar tiempo adicional.

En **Configurar Faro de Cloudata**, usa **Buscar actualizaciones** para consultar y abrir la descarga oficial de una versión nueva. Windows solicita permisos de administrador al ejecutar el instalador.

Si tienes instalada la versión 1.0.3 o anterior, descarga una vez `Faro-Setup-1.0.4-win-x64.exe` desde el panel familiar o la [publicación oficial](https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases). El buscador anterior reconocía únicamente el nombre histórico del instalador. Desde 1.0.4, **Buscar actualizaciones** reconoce los instaladores Faro; no se publican copias con el nombre anterior.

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
- Desinstalación administrada que retira únicamente el bloque de hosts de Faro de Cloudata y sus credenciales locales.
- Escritura atómica de hosts, preservación de comentarios y entradas externas, detección de conflictos y reintento periódico si falla la resolución de SafeSearch.

## Alcance de protección

El filtrado con `hosts` es una protección básica de dominios exactos. No inspecciona HTTPS, no reconoce todos los subdominios y puede ser evadido por VPN, proxies, acceso por IP o cambios de red. Las categorías complementan las reglas con las listas de dominios resueltas por el servidor; no constituyen una clasificación de toda la web. No se capturan mensajes, contraseñas, pulsaciones, audio ni vídeo.

El archivo hosts es global a Windows. Por eso Faro de Cloudata aplica ese filtro únicamente mientras está activa la cuenta infantil y no hay otra sesión de usuario activa. Al cambiar a una cuenta adulta se retiran esas reglas; el panel informa `hosts_filter=false`. Los límites de aplicaciones siguen siendo específicos de la cuenta infantil.

Una cuenta supervisada con permisos de administrador conserva la capacidad de cambiar la configuración de Windows y de modificar o desinstalar Faro de Cloudata. Los controles se aplican a la sesión de la cuenta vinculada mientras el servicio está activo.

## Compilar y probar

En Windows, desde la raíz del repositorio:

```powershell
.\clients\windows\bootstrap-tools.ps1
.\clients\windows\build.ps1
```

Las herramientas se descargan en `.tools`, ignorado por Git. El archivo NSIS se valida contra su SHA256 publicado antes de ejecutarlo. También se pueden suministrar `-Dotnet` y `-MakeNsis` a `build.ps1` si ya se dispone de las herramientas.

La compilación ejecuta pruebas de vinculación de administradores, consultas de actualización, límites, horarios y recuperación de la cola. Produce `artifacts/windows/Faro-Setup-1.0.4-win-x64.exe`, `SHA256SUMS.txt` y `artifact.json`. GitHub Actions verifica el nombre Faro, el arranque, el ícono, la actualización desde 1.0.3 con configuración conservada y la desinstalación en un Windows de ensayo. El instalador histórico se descarga únicamente como base de esa prueba, validando su SHA256; no se redistribuye con la nueva versión.

Para comprobar la comunicación con un servicio ya instalado sin abrir el asistente, ejecutar `Niduvia.exe --diagnostics` desde una consola administradora. Devuelve un estado JSON sin credenciales y un código de salida 0 si el servicio responde, 1 si falla. La [matriz de auditoría](AUDIT.md) separa las pruebas automatizadas de las verificaciones pendientes en equipos familiares.

El instalador generado para el piloto **no tiene firma Authenticode**. La firma comercial y las pruebas de instalación, actualización, suspensión, reinicio y desinstalación en una máquina de ensayo forman parte de la validación de distribución. La compilación y las pruebas de lógica no prueban por sí solas la aplicación real de controles en todas las ediciones/configuraciones de Windows.

## Referencias de implementación

- [Servicios Windows en .NET](https://learn.microsoft.com/dotnet/core/extensions/windows-service)
- [WTSQueryUserToken](https://learn.microsoft.com/windows/win32/api/wtsapi32/nf-wtsapi32-wtsqueryusertoken)
- [CreateProcessAsUser](https://learn.microsoft.com/windows/win32/api/processthreadsapi/nf-processthreadsapi-createprocessasuserw)
- [NSIS](https://nsis.sourceforge.io/Download)
- [Datos de versiones y hashes NSIS](https://nsis-dev.github.io/release-data/versions.json)
