# Mihon Upscale SE — compilación 0A

Base: tag `v1.3.24` de `HaoweiLi97/mihon_img_upscale`, commit
`b69635f62bc06add90e9780654a50b6ad3597dc0`. Comprueba el tag con
`git rev-parse 'v1.3.24^{commit}'` y compila desde el commit del fork, con `.git`
presente. El historial superficial afecta al contador Git embebido; para repetir
el mismo APK usa la misma profundidad de historial y clave. No se ha comprobado
reproducibilidad byte a byte.

## Herramientas

| Componente | Versión |
| --- | --- |
| Gradle Wrapper / Android Gradle Plugin | 9.8.1 / 9.4.1 |
| Kotlin | 2.4.21 (proyecto), 2.4.10 (integrado en Gradle) |
| Java | JDK 21 (Temurin en CI); compatibilidad del código Java/JVM 17 |
| Android SDK | Compilación API 37.2, objetivo 36, mínimo 26 |
| Android NDK | `28.2.13676358` para el JNI de `:app`; el catálogo general declara `29.0.14206865` |
| CMake | 3.22.1 con Ninja del SDK; C++17 y `glslc` del NDK |
| ncnn | `20260113`, Vulkan/SimpleVK, estático con OpenMP y glslang; incluido en Git |

Se necesita Git, un JDK, Android SDK Command-Line Tools, acceso inicial a las
distribuciones de Gradle y a Google Maven, Maven Central, Gradle Plugin Portal y
JitPack. `gradle.properties` configura hasta 4 GiB de heap para Gradle. En Linux:

```sh
export JAVA_HOME=/ruta/al/jdk-21
export ANDROID_HOME="$HOME/Android/Sdk"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/latest/bin:$ANDROID_HOME/platform-tools:$PATH"
sdkmanager --licenses
sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" \
  "ndk;28.2.13676358" "ndk;29.0.14206865" "cmake;3.22.1"
```

No es necesario descargar ncnn ni configurar `ncnn.sdk.dir`. Para comprobar los
archivos ARM64 del SDK incluido:

```sh
sha256sum third_party/ncnn-20260113-android-vulkan/arm64-v8a/lib/*.a
```

SHA-256 de `libncnn.a`:
`e99c8211b0e8a9cadb3595207bde1d85df19519674acdf7afa9bcc572f37b036`.
JNI también enlaza `android`, `log`, `jnigraphics`, `GLESv3`, `EGL` y `dl` del
NDK. Se mantienen los binarios precompilados que resuelve Gradle, entre ellos
QNN Runtime 2.49.0, LiteRT y su runtime MediaTek 2.3.0 (cabeceras C 2.2.0
incluidas), libarchive 1.1.7, Conscrypt 2.7.0, image-decoder 17, WebGPU Viewer
52, QuickJS `547f5b1597` y AndroidX SQLite Bundled 2.7.1.

## Firma y APK

Genera una clave **solo para SE** una vez y conserva una copia privada; para
actualizar en el dispositivo, usa siempre la misma clave y variante:

```sh
umask 077
mkdir -p "$HOME/.local/share/mihon-upscale-se/signing"
keytool -genkeypair -storetype PKCS12 \
  -keystore "$HOME/.local/share/mihon-upscale-se/signing/mihon-upscale-se.p12" \
  -alias mihon-upscale-se -keyalg RSA -keysize 3072 -validity 10000 \
  -dname 'CN=Mihon Upscale SE'
```

Copia `keystore.properties.example` a `keystore.properties` (ignorado por
Git, permisos `600`). Completa `storeFile` con la ruta absoluta (sin `$HOME`),
`keyAlias` con `mihon-upscale-se`, y ambas contraseñas con la del PKCS#12.
Para este build no uses `MIHON_GITHUB_RELEASE` ni definas `QNN_SDK_ROOT`,
`QNN_DLC_DIR`, `QNN_W8A8_DLC_DIR`, sus equivalentes en Gradle/`local.properties`
ni rutas de activos MediaTek. CMake compila la alternativa `MIHON_ENABLE_QNN=0`
sin cabeceras ni librerías de un SDK instalado. El AAR de QNN de Maven sigue
siendo una dependencia; el SDK completo de Qualcomm y los DLC son opcionales.

```sh
./gradlew :app:assembleRelease -Pdist=local
./gradlew :app:testDebugUnitTest -Pdist=local
apk=app/build/outputs/apk/release/app-release.apk
"$ANDROID_HOME/build-tools/37.0.0/apksigner" verify --print-certs "$apk"
"$ANDROID_HOME/build-tools/37.0.0/aapt" dump badging "$apk" |
  grep -E '^(package:|application-label:|native-code:)'
```

Debe aparecer `app.mihon.upscale.se`, `Mihon Upscale SE` y únicamente
`arm64-v8a`. `-Pdist=local` desactiva la telemetría y el actualizador upstream.
Conserva el APK y su SHA-256 antes de probar versiones nuevas.

## Prueba en Redmi Pad SE de 11 pulgadas

1. Activa la depuración USB. Comprueba con `adb devices`, `adb shell getprop
   ro.product.device`, `adb shell getprop ro.product.cpu.abilist` y `adb shell
   getprop ro.build.version.release`; espera `xun` y `arm64-v8a` en la lista de
   ABI.
2. Con ambas apps originales instaladas, ejecuta `adb install -r "$apk"`.
   Comprueba con `adb shell pm list packages app.mihon` que `app.mihon`,
   `app.mihon.upscale` y `app.mihon.upscale.se` siguen presentes.
3. Abre SE, selecciona una carpeta nueva y exclusiva para SE en el asistente y
   copia un capítulo de prueba a su subcarpeta `local`. Ábrelo desde **Explorar
   → Fuente local**, desplázate y verifica que recuerda el progreso al volver
   a abrirlo. Opcional: exporta y restaura un respaldo de SE sin ajustes.
4. Reabre las originales y comprueba su biblioteca y descargas. Para retirar
   la prueba, respalda primero los datos de SE si quieres conservarlos y
   desinstala únicamente `app.mihon.upscale.se`.

El paquete separa los datos privados y deriva las autoridades `.provider` y
`.shizuku` y el callback OneDrive. El nombre también separa las rutas públicas
por defecto. El selector permite compartir carpetas deliberadamente: durante la
prueba no elijas una de las originales. Los esquemas de enlaces y autenticación
heredados de otros servicios pueden seguir ofreciendo varias apps.

## Licencias y pesos

- Fork/upstream y cabeceras de LiteRT: Apache-2.0; se conservan `LICENSE` y
  `third_party/litert-c-2.2.0/LICENSE`. ncnn: BSD-3-Clause; glslang conserva
  sus avisos de terceros en cabeceras. Los shaders Anime4K incluyen avisos
  MIT o Unlicense según el archivo. Rigen los términos propios de Qualcomm para
  su runtime, independientemente de que no se instale el SDK.
- Los `ATTRIBUTION.txt` de los assets identifican NomosUni SPAN (CC BY 4.0),
  sudo UltraCompact y AnimeJaNai v2 (CC BY-NC-SA 4.0; AnimeJaNai se descarga
  bajo demanda). La licencia del código principal no concede derechos sobre los
  pesos. Para redistribución pública queda pendiente confirmar las condiciones
  y procedencia de las demás conversiones de pesos heredadas (Waifu2x,
  Real-CUGAN y Real-ESRGAN) y los avisos completos aplicables a los binarios.
  Ningún modelo cambia en 0A. Para registrar los SHA-256 de los `.bin` incluidos:

  ```sh
  git ls-files -z 'app/src/main/assets/*.bin' | xargs -0 sha256sum
  ```
