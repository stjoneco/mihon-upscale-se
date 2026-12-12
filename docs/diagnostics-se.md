# 0B — Diagnóstico de rendimiento en Redmi Pad SE

Base: Mihon Upscale `v1.3.24`, `b69635f62bc06add90e9780654a50b6ad3597dc0`,
más la fase 0A `d4c241957781651f05f7145dc0753fb99b43610b`.
El APK `1.3.24-se-diag` (código 61) conserva `app.mihon.upscale.se`, la clave
y el ABI `arm64-v8a` de 0A. Usa el procedimiento de [compilación SE](build-se.md).

## Medir y exportar sin ordenador

1. Abre el APK desde Archivos en la tablet y confirma **Actualizar** si ya
   tienes SE. Usa una carpeta dedicada a SE y un capítulo local de prueba.
2. En el lector, abre los ajustes de **Filtros / Mejora de imágenes**.
   Activa **Performance diagnostics → Start measurement**. El interruptor de
   diagnóstico y el de mejora son independientes: deja la mejora apagada para
   una prueba de control, o actívala y conserva el mismo modelo y ajustes
   durante una prueba comparable.
3. Cierra los ajustes y lee normalmente. Haz sesiones separadas en modo
   paginado y Webtoon. Usa páginas nuevas para medir preparación sin caché;
   repite con las mismas páginas para medir recuperación, sin borrar datos.
   Para la prueba de umbral, usa una imagen local de 600 × 900 y un umbral de
   ancho de 599; después restaura el ajuste.
4. Regresa a los ajustes, pulsa **End measurement** y consulta el resumen.
   **Share CSV** abre el selector de Android; elige un destino para guardar o
   compartir `mihon-se-diagnostics.csv`. El CSV contiene capacidades, ajustes
   al inicio y eventos. **Delete diagnostic records** borra la sesión en
   memoria y la copia temporal de SE; las copias que compartiste se gestionan
   en su destino. Exporta antes de cerrar el proceso o iniciar otra sesión.

## Qué significa el CSV

- `elapsed_ms` usa `elapsedRealtime` relativo al inicio de sesión. Cada
  `page` representa una página **o segmento**, y cada `attempt` una solicitud.
  `configuration` es un ordinal anónimo de la clave de caché. Los intentos
  fuera de sesión y las cachés anteriores pueden carecer de historial de
  procesamiento. No se guardan rutas, URLs, títulos, identificadores de la
  biblioteca, credenciales ni imágenes.
- En una solicitud nueva, la cola libera la petición a Coil; el decoder
  comprueba la caché, decodifica, verifica límites, prepara y llama a JNI.
  `PROCESSED` significa que JNI devolvió un bitmap. `POSTPROCESSED` mide el
  trabajo Kotlin posterior. El escritor recibe el bitmap, codifica y publica
  el archivo mediante el renombrado ya existente. Solo entonces emite `SAVED`.
- Desde `READ_STARTED` hasta `RECOVERED` se mide lectura y validación, con
  decodificación incluida en la ruta Coil, o con una observación adicional de
  decodificación en la ruta Webtoon. El paginado puede usar caché en la carga
  inicial o en la sustitución posterior. Webtoon decodifica y dibuja tiras.
  `ASSIGNED` significa entrega al visor; `ORIGINAL_DRAWN` y `ENHANCED_DRAWN`
  requieren un hijo visible y listo que pasó por la ruta de dibujo. En paginado
  se espera a que termine la transición hacia el hijo mejorado. Esto observa
  el dibujo en la vista, no la confirmación de SurfaceFlinger o del panel.
  Las composiciones dobles, CSTR fuera del visor común y las superposiciones
  sin atribución inequívoca no cuentan como dibujos mejorados confirmados.
- Las diferencias `QUEUED → STARTED`, `DECODE_STARTED → DECODED`,
  `PREPARE_STARTED → PREPARED`, `INIT_STARTED → INIT_FINISHED`,
  `INFER_STARTED → PROCESSED`, `PROCESSED → POSTPROCESSED` y
  `WRITE_STARTED → ENCODED → SAVED` dan los costes principales. JNI incluye
  conversión, transferencias, inferencia y acabado nativo. La preparación de
  modelos incluye extracción, carga y tiempo de caché caliente; no se añaden
  sincronizaciones de GPU. El tamaño del visor en eventos de dibujo es el
  área del hijo, no el tamaño de la textura ni el área recortada exacta.
- `ENGINE` indica la ruta alcanzada en JNI y los flags ncnn de la red.
  La enumeración Vulkan/FP16 del dispositivo se registra por separado. El
  modo ncnn y esos flags no certifican la precisión de cada shader u operador.
  La precisión efectiva de un runtime NPU queda desconocida cuando JNI no la
  expone. `vulkan_driver_raw` es el valor del fabricante, sin interpretarlo
  como versión semántica. El sondeo Vulkan puede inicializar la instancia
  ncnn al comenzar una sesión; para frío estricto del driver, el coste de ese
  sondeo no forma parte de los tiempos por página.
- `SKIPPED` separa umbral, marcador previo y combinación de backend/modelo;
  `FAILED` identifica, entre otras causas, lectura, memoria, configuración,
  retorno JNI sin resultado, codificación y escritura. Algunos fallos de carga
  devuelven solo `false`; quedan agrupados como inicialización/activos. Un
  retorno nativo genérico tampoco identifica por sí solo un `VkResult`. Un
  fallo de inicialización o inferencia puede crear un marcador de omisión en
  la implementación heredada. Registrar ese hecho no modifica el marcador,
  la cancelación, el reintento ni la recuperación del original.
- Los conteos del resumen agregan páginas/segmentos; los errores son eventos
  y varias categorías pueden incluir una misma página. Mediana y p95 de rango
  más próximo se calculan de `STARTED` a `PROCESSED` para intentos completos.
  Páginas/s divide las páginas procesadas únicas por la duración de sesión.
  «Disponible antes del primer dibujo» solo usa páginas elegibles con un
  primer dibujo confirmado en la sesión y un `SAVED` anterior observable de
  la misma configuración; no estima el tiempo de observación de cachés
  preexistentes ni reconstruye llegadas anteriores a la sesión.

El diagnóstico empieza desactivado. Conserva una sesión de hasta 8192
eventos, conserva el prefijo si alcanza el límite e informa de pérdidas. La
PSS (KiB) y el estado térmico se muestrean fuera del hilo principal como máximo
una vez cada cinco segundos mientras se inicia trabajo. No se escriben eventos
en disco hasta exportar. No se mide consumo de batería, jank, sincronización del
compositor ni latencia de cada bloque en esta fase.
