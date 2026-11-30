# Actualizaciones manuales de Faro para Android 1.0.3

El instalador del piloto se llama **Faro-1.0.3-android-pilot.apk**. Esta versión conserva los identificadores de Android, el certificado, el almacenamiento y las direcciones del servicio para actualizar sin perder la vinculación. No se publica un instalador duplicado con la marca anterior.

## Primera actualización a Faro 1.0.3

Si tienes 1.0.2 o una versión anterior, abre el panel o la publicación oficial, descarga **Faro-1.0.3-android-pilot.apk** e instálalo encima, sin desinstalar. La búsqueda de 1.0.2 reconoce únicamente los nombres anteriores y no puede descubrir el archivo Faro. A partir de 1.0.3, el botón **Buscar actualizaciones** reconoce los archivos Faro.

## Buscar las siguientes versiones

El botón está disponible antes y después de vincular el teléfono. Sólo consulta al pulsarlo, mediante HTTPS al canal fijo:

`https://api.github.com/repos/jorgeflores-cloudata/niduvia.family.cloudata.solutions/releases?per_page=15`

La búsqueda incluye publicaciones prerelease, descarta borradores y exige tags `vX.Y.Z`. Selecciona la versión numérica mayor del archivo `Faro-X.Y.Z-android-pilot.apk` que supere la instalada. Conserva compatibilidad de lectura con los archivos históricos del canal; a igual versión de APK, prefiere Faro, después el tag de producto más reciente. El tag puede tener una versión distinta del APK. Se descartan archivos Windows, APK sin firmar, otros productos y enlaces que no coincidan exactamente con el repositorio oficial.

1. Abre Faro y pulsa **Buscar actualizaciones**.
2. Si hay una versión nueva, revisa el aviso y pulsa **Abrir descarga**.
3. El navegador abre el archivo en GitHub. La aplicación no lo descarga automáticamente.
4. Abre el APK descargado y confirma **Actualizar** en Android. No desinstales antes la versión actual.

Android comprueba el identificador del paquete, el número de versión y la firma. Para el canal piloto se conservan `com.cloudata.niduvia.debug` y el certificado utilizado en las versiones anteriores. Instalar encima conserva los datos privados, la clave de Android Keystore, la vinculación y las reglas locales. El cliente no cambia permisos de instalación ni omite confirmaciones. Si Android rechaza una firma incompatible, no se debe desinstalar para forzar la actualización.

La búsqueda no usa el token del dispositivo, no comparte datos de la familia con GitHub y no modifica la configuración local. Si falla la consulta o no hay una versión mayor, la interfaz lo informa y la protección sigue funcionando con las reglas guardadas.

## Pruebas

Las regresiones JVM cubren comparación numérica, prereleases, diferencia entre tag y APK, compatibilidad de lectura histórica, preferencia Faro en distintos órdenes, borradores, nombres ajenos, enlaces externos/HTTP, archivos incompletos, igualdad o versión anterior, metadatos inválidos y ventana de quince publicaciones.

`smoke-upgrade.sh` sólo se ejecuta en un emulador desechable de GitHub Actions. Construye el APK 1.0.2 del commit `6f38ba650f041a55e368cb414a6abc4a609d6ad3` y el APK actual con la misma clave debug del runner. Instala el primero, escribe un marcador en los datos privados mediante `run-as`, ejecuta `adb install -r` con el nuevo y comprueba versión, firma y persistencia. Rechaza equipos físicos y no borra datos de instalaciones personales.

```sh
# Job de GitHub Actions con un solo emulador arrancado y JDK 17 / SDK 35:
bash clients/android/smoke-upgrade.sh
```

La prueba del marcador acredita la conservación del directorio privado durante la actualización. No equivale a una prueba con una familia real ni sustituye la validación de permisos y hardware en los dispositivos del piloto.
