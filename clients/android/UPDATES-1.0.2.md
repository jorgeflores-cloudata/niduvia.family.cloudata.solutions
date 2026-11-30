# Actualizaciones manuales de Android 1.0.2

Esta versión presenta la marca **Faro de Cloudata**. El nombre visible cambia a Faro, mientras que los identificadores de Android, el certificado, el almacenamiento, las direcciones de servicio y los nombres de los APK del canal piloto se conservan para actualizar sin perder la vinculación.

El botón **Buscar actualizaciones** está disponible antes y después de vincular el teléfono. La consulta se realiza sólo al pulsarlo, mediante HTTPS al canal fijo:

`https://api.github.com/repos/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases?per_page=15`

El botón se incorpora en 1.0.2. Quien tenga 1.0.0 o 1.0.1 debe descargar esta primera actualización desde el panel o la publicación oficial e instalarla encima, sin desinstalar. A partir de ahí podrá comprobar las siguientes versiones desde la aplicación.

La búsqueda incluye publicaciones marcadas como prerelease, descarta borradores y exige tags `vX.Y.Z`. Selecciona la versión numérica mayor del asset `Niduvia-X.Y.Z-android-pilot.apk` que supere la versión instalada. La versión del producto en el tag puede ser distinta de la versión del APK. Se descartan artefactos Windows, APK sin firmar, archivos de otros productos y enlaces que no coincidan con el repositorio oficial.

## Actualizar conservando la vinculación

1. Abre Faro y pulsa **Buscar actualizaciones**.
2. Si hay una versión nueva, revisa el aviso y pulsa **Abrir descarga**.
3. El navegador abre el archivo en GitHub. La aplicación no lo descarga automáticamente.
4. Abre el APK descargado y confirma **Actualizar** en Android. No desinstales antes la versión actual.

Android comprueba el identificador del paquete, el número de versión y la firma. Para el canal piloto se conservan `com.cloudata.niduvia.debug` y el certificado utilizado en 1.0.0 y 1.0.1. Instalar encima conserva los datos privados, la clave de Android Keystore, la vinculación y las reglas locales. El cliente no cambia permisos de instalación ni omite las confirmaciones del sistema. Si Android rechaza una firma incompatible, no se debe desinstalar para forzar la actualización.

La búsqueda no usa el token del dispositivo, no comparte datos de la familia con GitHub y no modifica la configuración local. Si falla la consulta o no hay una versión mayor, la interfaz lo informa y la protección sigue funcionando con las reglas guardadas.

## Pruebas

Las regresiones JVM cubren comparación numérica, inclusión de prereleases, diferencia entre tag y APK, borradores, nombres ajenos, enlaces externos/HTTP, archivos incompletos, igualdad o versión anterior, metadatos inválidos, desempate por tag y ventana de quince publicaciones.

`smoke-upgrade.sh` es una prueba exclusiva de un emulador desechable en GitHub Actions. Construye el APK 1.0.1 del commit fijado y el APK actual con la misma clave debug generada en el runner. Instala el primero, escribe un marcador en los datos privados mediante `run-as`, ejecuta `adb install -r` con el nuevo y comprueba versión y persistencia. Rechaza equipos físicos y no borra datos de instalaciones personales.

```sh
# Dentro de un job GitHub Actions con un solo emulador arrancado y JDK 17 / SDK 35:
bash clients/android/smoke-upgrade.sh
```

La prueba de marcador acredita conservación del directorio privado de la aplicación durante la actualización. No equivale a una prueba con una familia real ni elimina la necesidad de validar permisos y hardware en los dispositivos del piloto.
