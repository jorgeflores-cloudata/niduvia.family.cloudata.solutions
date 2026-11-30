# Faro de Cloudata para Android 1.0.3

Esta actualización conserva el identificador del piloto y su certificado para actualizar instalaciones 1.0.0, 1.0.1 y 1.0.2. La revisión de funciones, correcciones y pruebas está en [AUDIT-1.0.1.md](AUDIT-1.0.1.md). Incluye contabilidad de uso transaccional, bonos con vencimiento absoluto, prioridad de SOS, manejo de consentimiento y comprobaciones DNS adicionales.

Cliente Android nativo para el perfil infantil. El adulto administra la familia desde `https://family.cloudata.solutions/niduvia` y genera un código temporal para vincular el teléfono. Los tokens de dispositivo, la política y la cola local se cifran mediante AES-GCM con una clave de Android Keystore. La aplicación no usa cuentas de Dova ni sus servicios.

## Instalación del piloto

1. Descarga el APK **Faro-1.0.3-android-pilot.apk** del canal oficial de tu familia. Es una compilación de piloto firmada con certificado de desarrollo, distinta de una distribución comercial en Google Play.
2. Instálalo en Android 8 o posterior. Android pedirá permiso para instalar desde el origen elegido.
3. En el panel web, crea el perfil infantil y elige vincular un dispositivo Android. El código vence y sólo se puede utilizar una vez.
4. Abre Faro, introduce el código y el nombre del teléfono. La dirección predeterminada de API es `https://family.cloudata.solutions/niduvia/api`.
5. Activa acceso al uso y la protección de aplicaciones con Accesibilidad. Faro explica cada permiso antes de abrir Ajustes. Android puede exigir una confirmación adicional para aplicaciones instaladas fuera de Google Play.
6. Activa por separado el filtro DNS y, si lo deseas, la ubicación. La ubicación exige tanto el consentimiento local como la opción activada por el adulto en el panel.

El dispositivo muestra siempre el estado de cada permiso y la última sincronización. La notificación de protección permite volver al panel local. No hay instalación oculta, grabación de audio o cámara, lectura de mensajes, contraseñas, pulsaciones ni contenido de pantallas.

## Funciones implementadas

- Reglas de tiempo diario, descanso nocturno y pausa remota.
- Aplicaciones bloqueadas y límites individuales por nombre de paquete.
- Registro del uso de aplicaciones en primer plano, con pantalla encendida y desbloqueada; las aplicaciones de recuperación y emergencia quedan excluidas.
- Aplicación de la última política recibida sin conexión, almacenamiento local cifrado y cola de eventos con identificadores únicos para reintentos.
- Solicitud de 15 minutos adicionales al adulto y botón de aviso SOS al panel. El SOS no sustituye un servicio de emergencia; requiere conexión para entregarse.
- Ubicación opcional con precisión reportada y batería para alertas y zonas seguras administradas desde el servidor.
- Filtro DNS local basado en `VpnService`: rutas únicamente para el servidor DNS virtual, consultas ascendentes protegidas fuera de la VPN, listas de dominios y categorías curadas recibidas del servidor. Los dominios permitidos tienen prioridad.
- Redirección DNS SafeSearch para los dominios de búsqueda de Google, Bing y YouTube contemplados por el cliente. La dirección de la API siempre queda accesible.
- Inventario de aplicaciones lanzables para el panel, sin solicitar acceso indiscriminado a todas las aplicaciones instaladas.

## Límites que debe conocer la familia

- El filtro DNS no inspecciona HTTPS ni descifra tráfico. Las consultas permitidas se envían al resolvedor público de Cloudflare `1.1.1.1`; el tráfico general conserva la conexión del dispositivo. No filtra las conexiones por IP, el DNS cifrado que una aplicación resuelve por su cuenta o una VPN diferente. Android sólo permite una VPN activa. El cliente muestra una advertencia al detectar DNS privado.
- El transporte implementado es DNS UDP sobre IPv4; no es un proxy de tráfico general ni un cortafuegos completo. Las categorías corresponden a un catálogo curado, no a una clasificación universal de Internet.
- Accesibilidad debe permanecer activa para impedir abrir aplicaciones. La aplicación no oculta Ajustes ni bloquea las llamadas de emergencia. Un usuario con control administrativo, acceso a modo seguro o capacidad de desinstalar/revocar permisos puede desactivar la protección.
- Las políticas guardadas siguen vigentes offline, pero los cambios remotos, solicitudes y avisos sólo llegan al reconectar. Se retienen hasta 5.000 eventos; si se supera el límite, la interfaz avisa de la pérdida de los más antiguos.
- Durante un mismo arranque, los horarios usan la hora del servidor sincronizada con el reloj monotónico del teléfono. Tras reiniciar sin conexión, se utiliza temporalmente la hora local; esta protección no equivale a administrar el dispositivo como propietario empresarial.
- Android y algunos fabricantes pueden detener servicios, restringir arranque automático o requerir abrir la app después de reiniciar. La visibilidad del dispositivo en el panel depende de su último contacto, no de una promesa de conexión permanente.
- La compilación y los tests de lógica no sustituyen la validación física de permisos, batería, reinicios, VPN y protección en las versiones y fabricantes previstos para el piloto.

## Actualizar la app instalada

Si tienes 1.0.2 o una versión anterior, descarga **Faro-1.0.3-android-pilot.apk** desde el panel o la publicación oficial e instálalo encima, sin desinstalar. La búsqueda incluida en 1.0.2 sólo reconoce los nombres anteriores; 1.0.3 incorpora los archivos Faro para las siguientes actualizaciones. La firma y el identificador de Android siguen siendo los mismos.

Pulsa **Buscar actualizaciones** dentro de Faro. La búsqueda manual consulta únicamente el repositorio oficial, incluye prereleases y ofrece abrir el APK piloto más reciente. Instálalo encima de la versión actual, sin desinstalar, para conservar la vinculación. Android confirma la instalación y comprueba la firma. Consulta [UPDATES-1.0.3.md](UPDATES-1.0.3.md) para el flujo y sus pruebas.

## Compilar

Requisitos: JDK 17, Android SDK Platform 35, Build Tools 35.0.0. El proyecto incluye wrapper de Gradle 8.11.1, Android Gradle Plugin 8.9.1 y Kotlin 2.1.10.

```powershell
$env:JAVA_HOME = 'C:\ruta\jdk-17'
$env:ANDROID_SDK_ROOT = 'C:\ruta\android-sdk'
.\clients\android\build.ps1 -Variant Debug
```

En Linux/macOS con los mismos requisitos:

```sh
cd clients/android
sh gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug
```

`build.ps1 -Variant Release` produce un APK **sin firmar**. No es instalable hasta que el responsable de distribución lo firme con su certificado privado usando las herramientas oficiales de Android. No se incluye ninguna clave privada en Git. Conservar el certificado elegido es necesario para futuras actualizaciones de una misma instalación.

## Verificación

Los tests cubren horario nocturno y zona horaria, límites de tiempo y bonos, precedencia de dominios permitidos, coincidencia de subdominios, paquetes DNS malformados, respuesta de bloqueo y generación de respuesta SafeSearch. `lintDebug` comprueba el manifiesto y las llamadas de plataforma.

Para validar en un teléfono de pruebas: vincular un perfil, restringir una app lanzable, comprobar bloqueo y desbloqueo tras sincronizar, agotar un límite, probar el descanso, retirar cada permiso y observar el estado web, desconectar la red y comprobar el caché, aprobar una solicitud, revocar el dispositivo desde el panel y confirmar que deja de enviar datos, y comprobar la ubicación y VPN con consentimiento explícito.
