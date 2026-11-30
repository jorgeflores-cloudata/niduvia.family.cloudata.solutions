# Auditoría Android 1.0.1

Revisión del cliente nativo, su contrato de API y sus límites de plataforma. Las verificaciones JVM comprueban algoritmos y transiciones de estado; no sustituyen la ejecución de los permisos y servicios en Android.

| Función | Corrección y comprobación | Límite de validación |
| --- | --- | --- |
| Vinculación | Servidor HTTPS obligatorio, error de código vacío visible, nueva vinculación limpia estado y consentimientos antiguos | Smoke de primer arranque y errores locales incluido para emulador; vinculación remota depende del backend |
| Horarios y límites | Reloj del servidor con tiempo monotónico, invalidación de ancla al reiniciar, fracciones acumuladas, cambio de fecha separado y bonos con expiración absoluta | Regresiones JVM para bonos, reloj, medianoche, cambio de aplicación y suspensión |
| Contabilidad offline | Contadores y buffer de eventos se guardan juntos en una transacción cifrada; eventos finalizados e inmutables cada 30 segundos o al cambiar contexto | Round-trip del estado, límites de lote, reintentos y reconciliación comprobados por tests |
| Bloqueo de apps | Se reevalúan reglas remotas aunque falte Usage Access; se conserva Accesibilidad como requisito de ejecución. No se registra éxito si Android no confirma la acción Inicio | Requiere prueba en emulador/dispositivo con Accesibilidad autorizada; no se declara invulnerable a desinstalación |
| Recuperación | Lista común de aplicaciones de emergencia, Ajustes, launcher y Niduvia. La pantalla de bloqueo actualiza razón y se cierra al recibir tiempo | Lectura de código y smoke de interfaz sin permisos; fabricantes pueden variar |
| Revocación | Respuestas con token anterior no cambian una nueva vinculación; un 401 de una sesión antigua tampoco revoca la nueva | Regresión de actualización condicional por sesión |
| Sitios y categorías | Allowlist primero; API de control siempre accesible; paquetes DNS se validan por pregunta, ID, clase y flags | Tests DNS JVM; catálogo de categorías curado, no clasificación universal |
| SafeSearch | Las consultas HTTPS/SVCB/CNAME y AAAA no pueden aportar rutas alternativas para los hosts restringidos; A usa destino seguro | Tests de decisiones y registros; no inspecciona HTTPS, IP directa ni DNS propio de cada app |
| VPN DNS | Consultas concurrentes con cola acotada, respuesta TCP ascendente para UDP truncado, no se retiene un fallo de DNS durante diez minutos; ciclo por instancia evita carreras | No se ha ejecutado TUN/consentimiento VPN en un dispositivo físico |
| Ubicación | Consentimiento local y política remota obligatorios; retirar consentimiento elimina ubicaciones pendientes. Sólo figura activa con proveedores y permisos utilizables | Tests de purga por consentimiento; permisos/FGS y GPS requieren Android real o emulador |
| SOS | Se guarda explícitamente como aviso al panel y se prioriza en la cola; no se promete llamada o llegada offline | API y cola deben sincronizar para entregarlo; no sustituye emergencias |
| Batería e inventario | Batería desconocida se envía como null; nombres de apps saneados y lista limitada a 200 apps lanzables | Metadatos revisados; no se solicita QUERY_ALL_PACKAGES |
| Actualizaciones | versionCode 2 y versionName 1.0.1. build.ps1 lee la versión del proyecto; BuildConfig suministra versión a interfaz y API | El APK piloto debe conservar el certificado de 1.0.0 para actualizar la instalación existente |

## Pruebas Android incluidas

El runner `com.cloudata.niduvia.SmokeInstrumentation` contiene cuatro casos: primer arranque, validación de código vacío, rechazo de URL HTTP antes de cualquier petición de red y relanzamiento sin permisos. Se niega a ejecutarse en hardware físico y requiere una instalación debug no vinculada. No borra datos de usuario ni concede permisos automáticamente.

```sh
cd clients/android
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
# Sólo en emulador limpio:
./gradlew connectedDebugAndroidTest
```

En el equipo local de esta revisión hay SDK Platform 35 y Build Tools, pero no binario de emulador, imágenes de sistema ni dispositivos en `adb devices`. Se compila el APK de pruebas; la ejecución de instrumentación queda para un emulador de CI o de pruebas. No se instaló la app en ningún dispositivo personal.

## Límites persistentes del producto

Una app Android convencional no equivale a un dispositivo gestionado como Device Owner. El usuario puede revocar permisos, cambiar a otra VPN, utilizar DNS cifrado propio o desinstalar. La aplicación informa sobre permisos y estado; no oculta esas limitaciones. Al reiniciar offline se usa la hora local hasta sincronizar. La entrega de SOS y cambios remotos necesita conexión.
