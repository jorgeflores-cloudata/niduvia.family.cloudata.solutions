# FARO de Cloudata

Control parental de Cloudata para Windows 11 y Android, administrado desde **https://family.cloudata.solutions/niduvia/**.

Primera versión para un piloto familiar. El producto tiene aplicación, base de datos, credenciales y servicios propios. Utiliza una base PostgreSQL exclusiva dentro de la instancia existente.

## Empezar con tu familia

1. Activa la cuenta del adulto mediante el enlace de configuración inicial generado por el administrador del servidor.
2. Crea un perfil por hijo o hija y configura tiempo diario, descanso, aplicaciones y navegación.
3. Abre **Instalar Faro**, descarga el instalador correspondiente y genera un código de vinculación.
4. Instala el aplicativo en el equipo del menor. En Windows, elige expresamente su cuenta estándar o administradora. En Android, completa el asistente de permisos.
5. Comprueba en **Dispositivos** la conexión, los permisos y la versión de reglas aplicada.

Los códigos son de un solo uso y caducan a los diez minutos. La contraseña del adulto no se introduce en el aplicativo del menor.

## Descargas del piloto

Los archivos y sus SHA-256 se publican en [GitHub Releases](https://github.com/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases) y en el panel autenticado.

- **Windows 11 x64:** `Faro-Setup-1.0.4-win-x64.exe`. Instalador autónomo, sin firma Authenticode. Admite cuentas administradoras y reconoce una instalación existente.
- **Android 8 o posterior:** `Faro-1.0.3-android-pilot.apk`. APK firmado para el piloto con certificado de desarrollo e identificador `com.cloudata.niduvia.debug`.

Desde la aplicación, pulsa **Buscar actualizaciones** para abrir la descarga oficial de una versión más reciente. Ejecuta el instalador o APK sobre la instalación existente y acepta **Actualizar**. El vínculo y la configuración local se conservan.

Si tienes Windows 1.0.3, Android 1.0.2 o una versión anterior, descarga esta actualización desde el panel o GitHub y aplícala sobre la instalación existente. Desde estas versiones, **Buscar actualizaciones** reconoce los archivos de Faro.

La versión Android de distribución (`com.cloudata.niduvia`) necesita una clave de firma definitiva y revisión para las tiendas. No se debe instalar un APK unsigned. No se han validado todavía los controles en dispositivos físicos de todas las versiones y fabricantes.

## Funciones

- Panel en español adaptable a computadora y celular, con la paleta de Cloudata.
- Perfiles familiares, dispositivos revocables y políticas con versiones.
- Tiempo diario, descanso nocturno, pausa y límites por aplicación.
- Dominios bloqueados y permitidos, listas iniciales por categorías y búsqueda segura en motores compatibles.
- Políticas y colas de actividad conservadas sin conexión.
- Solicitudes de tiempo adicional, reportes y estado de permisos.
- Android: ubicación voluntaria, zonas seguras, alertas de batería y botón de ayuda al panel familiar.

Consulta la [matriz de funciones y límites](docs/features.md) y la [auditoría del piloto](docs/auditoria-1.0.2.md).

## Estructura

| Ruta | Contenido |
| --- | --- |
| `backend/` | FastAPI, SQLAlchemy, PostgreSQL, autenticación, API y pruebas |
| `web/` | Panel HTML/CSS/JavaScript sin dependencias de ejecución |
| `clients/windows/` | Servicio y asistente C#/.NET 10, pruebas e instalador NSIS |
| `clients/android/` | Aplicativo Kotlin, Android SDK 35, pruebas y compilación |
| `deploy/` | Servicio systemd, Nginx y preparación de la base exclusiva |
| `scripts/` | Manifiesto de descargas y publicación de artefactos |
| `tests/` | Prueba de integración HTTP y DOM del panel |

## Desarrollo del panel y la API

Python 3.11 o posterior. SQLite se admite únicamente en desarrollo y pruebas; producción requiere PostgreSQL.

```powershell
python -m venv .venv
.venv\Scripts\python -m pip install -r backend/requirements.txt
$env:PYTHONPATH='backend'
$env:NIDUVIA_ENV='development'
$env:NIDUVIA_DATABASE_URL='sqlite:///./dev.db'
$env:NIDUVIA_PUBLIC_URL='http://127.0.0.1:8031/niduvia'
.venv\Scripts\python -m niduvia.cli migrate
.venv\Scripts\python -m niduvia.cli issue-setup-token
.venv\Scripts\python -m uvicorn niduvia.main:create_app --factory --host 127.0.0.1 --port 8031
```

Abre el enlace de configuración emitido por la CLI. No existen contraseñas ni usuarios predeterminados. El registro público está cerrado por defecto.

## Compilación y pruebas

```powershell
.venv\Scripts\python -m pytest backend/tests -q
./clients/windows/bootstrap-tools.ps1
./clients/windows/build.ps1
./clients/android/build.ps1 -Variant Debug
```

Android requiere JDK 17, Android SDK Platform 35 y Build Tools 35.0.0. El wrapper de Gradle está incluido y verifica el SHA-256 de su distribución. Las instrucciones de cada cliente están en sus respectivos README.

La prueba del panel usa Node y jsdom, crea un servidor y base temporales y comprueba activación, inicio de sesión, perfiles, reglas, emparejamiento y descargas reales:

```powershell
npm install --prefix .tools/web-test jsdom --no-audit --no-fund
node tests/web-smoke.cjs
```

GitHub Actions compila y prueba los tres componentes. Una compilación satisfactoria no sustituye las pruebas de instalación, reinicio, permisos y bloqueo en una máquina Windows y un Android de ensayo.

## Despliegue y acceso inicial

Consulta [despliegue en la VM](deploy/README.md) y [configuración del backend](backend/README.md). La API se publica en `/niduvia/api`. PostgreSQL conserva acceso local y el usuario de ejecución solo recibe permisos sobre la base de Niduvia.

Los datos familiares, tokens, claves de firma, archivos `.env`, herramientas y artefactos compilados no se guardan en Git. Las descargas se habilitan únicamente cuando su archivo y SHA-256 coinciden con el manifiesto.
