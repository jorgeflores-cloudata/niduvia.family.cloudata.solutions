# Despliegue de Faro de Cloudata en una VM existente

El despliegue utiliza Python 3.11+, PostgreSQL local y Nginx existentes. Mantiene la aplicación separada de otros productos y utiliza `/niduvia` como prefijo completo, incluido el inicio de sesión y los recursos estáticos.

## Recursos propios

- Código versionado: `/opt/niduvia/releases/1.0.3`.
- Enlace de versión activa: `/opt/niduvia/current`.
- Servicio: `niduvia.service`, usuario del sistema `niduvia`, puerto local `8041`.
- Configuración secreta: `/etc/niduvia/niduvia.env`, permisos `0640`.
- Base PostgreSQL: `parental_control`.
- Propietario de esquema: `parental_owner`, sin inicio de sesión.
- Ejecución: `parental_app`, sin privilegios de administración; permisos DML únicamente sobre su esquema.
- Descargas: `/var/lib/niduvia/downloads`, manifiesto y archivos comprobados.
- Virtual host Nginx propio para `family.cloudata.solutions`.

## Instalación

1. Comprobar puerto disponible, capacidad y respaldos del servidor. La aplicación no necesita acceso público al puerto 5432.
2. Copiar `backend`, `web`, `deploy`, `VERSION` y, cuando existan, `artifacts/public` a un directorio de versión bajo `/opt/niduvia/releases`.
3. Ejecutar `bash deploy/install.sh` como root dentro de ese directorio. El script crea únicamente recursos de Niduvia, genera la contraseña localmente y migra su esquema. Si ya existe una base con ese nombre sin la configuración esperada, se detiene para reconciliarla.
4. Instalar `deploy/nginx-http.conf` como un virtual host separado, validar con `nginx -t` y recargar. Añadir DNS A para el subdominio al servidor elegido.
5. Emitir un certificado HTTPS para ese subdominio con el cliente ACME existente. Terminar TLS en Nginx y enviar `X-Forwarded-Proto` correcto. No servir la sesión de producción solamente por HTTP.
6. Verificar `/niduvia/api/health` mediante HTTPS y el aislamiento de la nueva base. Mantener un respaldo fuera de la VM con restauración probada.

El servicio tiene un presupuesto inicial de 512 MB y una CPU. Ajustarlo después de medir carga; el cálculo de contraseñas limita su concurrencia para respetar ese presupuesto.

## Activar el primer adulto

Como root, cargar la configuración y ejecutar la CLI. El token se imprime una sola vez y caduca:

```bash
set -a
. /etc/niduvia/niduvia.env
set +a
cd /opt/niduvia/current
PYTHONPATH=backend .venv/bin/python -m niduvia.cli issue-setup-token --minutes 30
```

Compartir el enlace solo con el propietario por un canal privado. El token está en el fragmento de la URL, no en el registro HTTP del servidor. Una vez que existe un adulto, la configuración inicial queda deshabilitada. No guardar el enlace en Git, incidencias ni logs públicos.

## Actualizaciones y restauración

Compilar y probar antes de copiar una versión nueva. Hacer respaldo de `parental_control`, conservar la versión anterior y comprobar salud antes de activar Nginx. Las migraciones de 1.0.0 son iniciales y aditivas; no implementan automáticamente conversiones de futuras versiones.

Para revertir código, restaurar el enlace `/opt/niduvia/current` a una versión compatible y reiniciar solo `niduvia.service`. Una restauración de datos exige revisar compatibilidad de esquema y cambios posteriores al respaldo. No ejecutar scripts de eliminación de otras bases ni reemplazar configuraciones Nginx de otros productos.
