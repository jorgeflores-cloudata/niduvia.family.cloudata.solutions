# Auditoría funcional Windows 1.0.4

La revisión compara el contrato de API con el cliente, sus estados locales y la integración con Windows. Las pruebas de lógica y transporte usan un servidor HTTP simulado y archivos temporales; no instalan el agente, no crean servicios y no cambian el archivo hosts del equipo de desarrollo.

## Matriz de funciones

| Flujo | Resultado y corrección | Verificación |
| --- | --- | --- |
| Distribución Faro | Instalador con nombre Faro-Setup; producto y descripción Faro de Cloudata. Se conserva la identidad interna para actualizar encima de instalaciones anteriores. El buscador de nuevas versiones utiliza los assets Faro. | Pruebas del selector de releases; smoke de instalación, íconos y actualización desde el instalador 1.0.3 con SHA256 conocido. |
| Instalación y arranque SCM | El instalador utiliza las funciones nativas de Windows para registrar el servicio, sin el escapado de `sc.exe` que produjo el error 1639. | A cargo del smoke test en una VM Windows de CI. |
| Parada y apagado | Se cancela el trabajo, se espera a tareas de sincronización/canal y se retiran reglas propias. Una preparación DNS cancelada no puede escribir hosts después. | Prueba de cancelación antes y durante preparación de reglas; queda la prueba de apagado físico. |
| Desinstalación | Cierre UI, limpieza hosts y borrado de estado son pasos independientes. Los fallos devuelven código distinto de cero; el cierre de procesos espera su terminación. | Prueba de fallo de limpieza hosts con borrado de estado independiente; smoke test de desinstalación en CI. |
| Cuenta infantil | El asistente permite elegir una cuenta estándar o administradora por SID. Se informa si la cuenta conserva privilegios administrativos. El botón de actualización recarga cuentas y estado. | Prueba de vinculación y una política de pausa con el SID de una cuenta administradora de Windows; validación interactiva en equipos familiares pendiente. |
| Sesión y acompañante | Se vincula por SID. El servicio inicia el acompañante con el token de esa sesión y vigila sus reportes. Los fallos no se anuncian como monitor activo. | Revisión WTS/CreateProcessAsUser y prueba del heartbeat sin monitor. Prueba multiusuario real pendiente. |
| Políticas y HTTP | Un timeout no termina la sincronización. Una respuesta iniciada con credenciales anteriores no puede sobrescribir otra vinculación. Un lote de eventos fallido no impide recibir reglas nuevas. | Pruebas con HttpClient y respuestas retrasadas, timeouts y rechazo HTTP 422. |
| Conteo diario | Se contabiliza primer plano desbloqueado, incluyendo lectura y vídeo sin teclado. Se separa el uso de las pantallas protegidas del sistema. | Pruebas de límites y normalización. Comparación cronometrada en PC pendiente. |
| Medianoche y zona | Cada muestra representa un intervalo que termina en occurred_at. Se divide al cambiar el día y se reconcilia con el servidor al cambiar la zona. | Pruebas de medianoche local, contadores por día y cambio de zona. |
| Tiempo adicional | Se usan grants con expiración absoluta cuando los envía el servidor; el protocolo anterior conserva fallback por día. La lista vacía elimina bonos anteriores. | Pruebas de expiración offline después de cambiar zona. |
| Aplicaciones y pausa | Restricciones por ejecutable y límites por aplicación. Pausa, límite diario y descanso bloquean la sesión con aviso previo. Los fallos de bloqueo se reflejan en diagnóstico/estado degradado. | Pruebas de decisión; cierre de aplicaciones y LockWorkStation requieren validación real. |
| Categorías | Se usa el catálogo resuelto por el servidor. El catálogo reducido local solo sirve para políticas sin versión y no altera categorías de equipos ya vinculados. | Prueba de paridad de catálogo. |
| Hosts y SafeSearch | Solo se reemplazan bloques completos de NIDUVIA, preservando bytes ajenos. La escritura es atómica. Se detectan conflictos, se conservan destinos propios previos al fallar DNS y se reintenta periódicamente. | Pruebas sobre archivos temporales, Unicode, duplicados, conflicto y recuperación de DNS. |
| Varias sesiones | El filtro global de hosts se retira si hay otra sesión activa. Los límites por aplicación y bloqueo pertenecen solo a la cuenta infantil. | Revisión de selección de sesión; prueba simultánea real pendiente. |
| Cola y recuperación | IDs inmutables; la confirmación elimina solamente eventos reconocidos. Rechazos se guardan aparte y se notifican localmente. Confirmación incompleta conserva la cola. Si falla la escritura local, el acompañante todavía recibe la decisión de bloqueo y la advertencia; una muestra anterior a otra vinculación se rechaza. | Pruebas de reinicio, duplicados, rechazos, confirmación incompleta, disco lleno y muestra de vinculación anterior. |
| Solicitudes | Solicitud de 15 minutos y motivo, con prevención de doble envío local. El servidor decide aprobación. Código inválido/caducado y rate limit muestran errores concretos. | Contrato y simulación del transporte; prueba de aprobación con dos dispositivos pendiente. |
| Credenciales y canal local | Estado cifrado DPAPI de máquina, UI prohibida para operaciones criptográficas y ACL de SYSTEM/Administradores. El canal verifica sesión, identidad y ejecutable; diagnóstico no muestra tokens. | Revisión de API y pruebas de no reemplazar estado ante fallo de persistencia; smoke test de canal en CI. |

## Límites que se mantienen explícitos

- Windows no ofrece GPS ni geofencing en este cliente. Esas funciones corresponden al cliente Android.
- Hosts no inspecciona HTTPS, no clasifica toda la web y no evita todas las VPN, proxies, navegadores con DNS propio o accesos por IP. No produce un historial completo de navegación.
- Las cuentas administradoras pueden aplicar reglas de Faro de Cloudata y conservan la capacidad de modificar o desinstalar el aplicativo.
- El instalador del piloto no tiene firma Authenticode. La firma y las pruebas físicas en varias versiones de Windows siguen siendo necesarias antes de ofrecer una garantía comercial.
- Las pruebas de CI sin vinculación verifican instalación, arranque, IPC y retirada del servicio. No sustituyen comprobar límites y permisos con una sesión infantil real.

## Prueba funcional en una máquina de ensayo

1. Preparar la cuenta del menor y elegirla expresamente durante la vinculación. Repetir las pruebas en una cuenta estándar y en una administradora.
2. Verificar que aparece el acompañante solo en la sesión infantil y que el panel informa la versión aplicada y permisos observados.
3. Comprobar un límite de aplicación con un programa sin documentos abiertos; después pausa/descanso y bloqueo de sesión.
4. Desconectar Internet, continuar uso, reiniciar y verificar conservación de reglas y contadores. Reconectar y comprobar envío sin duplicados.
5. Aprobar tiempo adicional desde el panel y comprobar tanto su aplicación como su expiración.
6. Comprobar dominio bloqueado y permitido con DNS estándar, cambio a cuenta adulta, regreso al menor y ausencia de cambios en entradas hosts ajenas.
7. Actualizar y desinstalar, comprobar que el servicio desaparece y que solo se retiran las reglas/credenciales propias.
