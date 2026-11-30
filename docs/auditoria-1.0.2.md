# Auditoría funcional de NIDUVIA 1.0.2

La revisión cubrió las funciones implementadas en el piloto familiar. Esta entrega incluye el panel y el cliente Windows 1.0.2, y el cliente Android 1.0.1. Los dispositivos vinculados conservan su perfil y las reglas al actualizar.

| Función | Corrección o comprobación | Verificación |
| --- | --- | --- |
| Instalación y desinstalación en Windows | Se corrigió el error 1639 al registrar el ejecutable ubicado en Program Files. El instalador espera que el servicio se detenga antes de copiar o retirar archivos. | Prueba de instalación, reinstalación, actualización desde 1.0.1 y retiro del servicio, ejecutable, registro y estado local en Windows hospedado. |
| Inicio y permisos en Android | Se revisaron la configuración inicial, el asistente de permisos y el estado cuando los permisos se retiran. | Pruebas unitarias, análisis estático y prueba de primer inicio y validación en emulador Android API 35. |
| Cuenta, perfiles y aislamiento familiar | El inicio de sesión conserva la contraseña tal como se escribió. Se comprobó la caducidad de sesión, la activación de cuenta y el acceso a datos de la familia correspondiente. | Pruebas de API y del panel con base temporal. |
| Vinculación, desvinculación y estado | Los códigos de Windows y Android son independientes y de un solo uso. Los clientes descartan respuestas antiguas de sincronización al cambiar de vínculo. El panel indica cuándo el estado procede del último reporte. | Pruebas de API, simultaneidad en PostgreSQL, estado local en los clientes y navegación del panel. |
| Reglas, pausa, tiempo diario y descanso | Se revisaron el tiempo local, el cambio de día y los horarios nocturnos. El panel conserva los valores exactos y evita actualizar el perfil seleccionado con la respuesta tardía de otro perfil. | Pruebas de reglas, medianoche, zona horaria y guardado de perfiles. |
| Aplicaciones bloqueadas y límites | Se revisaron las reglas por ejecutable o paquete. Android aplica bloqueos con el permiso de accesibilidad aunque falte el permiso que mide el tiempo. | Pruebas de decisiones de política, coincidencia de aplicaciones y configuración de límites. |
| Dominios, excepciones, categorías y búsqueda segura | Se ajustaron la validación de dominios, la recuperación de errores del filtro Windows y las respuestas DNS de búsqueda segura en Android. | Pruebas de almacenamiento de hosts y sus marcadores, análisis de paquetes DNS y reglas por dominio. |
| Sincronización y funcionamiento sin conexión | Windows reintenta después de un timeout. Android persiste el uso y su cola en la misma operación. Los reintentos de lotes no duplican el uso en el servidor. | Pruebas de errores transitorios, cola, cambio de vínculo y concurrencia. |
| Tiempo adicional | Se comprobaron las solicitudes, la aprobación y el rechazo. La concesión se registra una sola vez y caduca a la hora aprobada, incluso sin conexión. | Pruebas de API, concurrencia, vencimiento de los bonos en los clientes y flujos del panel. |
| Actividad, alertas y estado de permisos | Se revisaron los reportes diarios, la actualización de dispositivos y las alertas leídas. El panel muestra cuándo un estado corresponde a un reporte anterior. | Pruebas de API, reportes y flujos del panel. |
| Ubicación y zonas seguras en Android | El cliente retira las ubicaciones pendientes al retirar el consentimiento. El panel elige el reporte más reciente del perfil. La API considera la precisión y compara los cruces de cada zona por separado. | Pruebas de privacidad, cambios de zona y dos dispositivos vinculados. |
| Batería y botón de ayuda en Android | Se revisó la generación de avisos y su entrega al panel de la familia. | Pruebas de procesamiento de eventos en la API y revisión del flujo del cliente. |
| Descargas y actualización | El panel muestra la versión de cada cliente y ofrece los binarios que coinciden con el manifiesto SHA-256. El APK del piloto conserva el certificado de la versión anterior. | Pruebas del manifiesto, el enlace del panel y la firma del APK. |

## Pruebas en los equipos del piloto

Las pruebas automatizadas cubren lógica, flujos web, un entorno Windows hospedado y un emulador Android. Queda pendiente una sesión con la PC de Dome y el teléfono familiar para verificar el comportamiento de las reglas con permisos reales.

- En Windows 11, vincular una cuenta estándar y comprobar el inicio de sesión tras reiniciar, las restricciones de apps, el bloqueo, la pausa y el filtrado con sesiones de adulto y menor.
- En Android, conceder y retirar los permisos de uso, accesibilidad, ubicación y VPN. Comprobar restricciones, reinicio, suspensión por batería, aviso de zona y botón de ayuda en el teléfono.
- En ambos, desconectar Internet, comprobar las reglas guardadas y verificar que el uso y las solicitudes se actualicen al reconectar.

El alcance de los filtros, el presupuesto compartido con dispositivos desconectados y los requisitos para ofrecer el producto comercialmente se detallan en la [matriz de funciones y límites](features.md).
