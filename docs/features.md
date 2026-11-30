# Funciones y alcance de Faro de Cloudata

La referencia funcional fue la gestión de tiempo, aplicaciones, navegación y ubicación descrita por [Kaspersky Safe Kids](https://www.kaspersky.com/safe-kids/how-it-works) y [Qustodio](https://help.qustodio.com/hc/en-us/articles/360005215597-What-is-Qustodio-and-what-can-I-do-with-it). El diseño, código y marca son propios. Una compilación correcta no equivale a una certificación de eficacia comparable.

| Función | Windows 11 | Android | Panel web |
| --- | --- | --- | --- |
| Vinculación con código temporal | Sí | Sí | Genera y revoca códigos |
| Tiempo activo y límite diario | Cuenta Windows seleccionada | Usage Access y accesibilidad | Ajuste y reportes |
| Descanso nocturno y pausa | Sesión del menor | Apps del menor, con excepciones esenciales | Configura horarios |
| Apps bloqueadas y límites | Nombre del ejecutable | Paquete de aplicación | Selección de apps observadas |
| Dominios y excepciones | Hosts administrado | VPN local que filtra DNS | Reglas y listas iniciales |
| Búsqueda segura | Motores compatibles por hosts | Motores compatibles por DNS | Activar o desactivar |
| Políticas sin conexión | Caché y cola protegidas | Caché y cola cifradas con Keystore | Muestra última sincronización |
| Tiempo adicional | Solicitud del menor | Solicitud del menor | Aprobar o rechazar |
| Ubicación y zonas | No | Con permiso y opción activa | Última ubicación y alertas |
| Batería y ayuda | No disponible como sensor móvil | Reporte y botón SOS | Avisos dentro del panel |
| Permisos y versión aplicada | Reportados por el servicio | Reportados por la aplicación | Estado real por equipo |

## Límites que deben conocer las familias

El filtro Windows afecta al archivo hosts global. Se suspende cuando hay una sesión adulta activa para evitar modificar su navegación. El archivo hosts no permite bloquear automáticamente todos los subdominios de un dominio; Android sí puede aplicar coincidencias de sufijo DNS. VPN, DNS cifrado y aplicaciones con resolutores propios pueden evitar estos filtros. Las listas por categoría incluidas son pequeñas y revisables, no una base comercial de clasificación.

La accesibilidad y Usage Access de Android son permisos voluntarios: si se desactivan, la protección pierde capacidades y el panel debe mostrarlo. Android puede limitar los servicios en segundo plano según fabricante y batería. El piloto requiere comprobar estas condiciones en el teléfono real.

Sin conexión, cada dispositivo conserva el último presupuesto conocido. Dos dispositivos desconectados pueden consumir simultáneamente ese presupuesto antes de sincronizar. Los reportes son registros del agente, no evidencia forense ni mediciones infalibles.

## Privacidad

Se registran identificadores de aplicación, duración, bloqueos, estado y, solo con consentimiento activo, ubicación. No hay grabación de pantalla, micrófono, cámara, pulsaciones de teclado ni contenido de mensajes. No se oculta la instalación. Los datos de cada familia se aíslan en el servidor. Las contraseñas se derivan con scrypt y las credenciales de agentes se guardan en el servidor únicamente como hash.

## Pendiente para distribución comercial

Pruebas en equipos y fabricantes reales, firma Authenticode del instalador, clave de firma Android definitiva y distribución revisada para las tiendas, revisión externa de seguridad, recuperación de cuenta y política de retención/borrado para clientes. El piloto no incluye cobros, notificaciones push/email ni monitorización de contenido privado de redes sociales.
