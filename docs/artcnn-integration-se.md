# 1D.1 — ArtCNN C4F16 DS en Mihon Upscale SE

Base v1.3.24: `b69635f62bc06add90e9780654a50b6ad3597dc0`. Punto de partida:
1D (`5f73c6610630e2795d19c82ae50cfddcbfc5a3db`). Referencias:
[selección 1D](ultralight-neural-se.md), [perfil SE](profile-se.md),
[recuperación](recovery-se.md) y [validación neuronal real](real-neural-validation-se.md).

## Integración

Identificador estable **20**, **ArtCNN C4F16 DS 2×**. En `.dev` aparece en el
selector Vulkan existente y es el modelo del perfil Redmi Pad SE, tanto en
automático por resolución como en restauración explícita. El interruptor
global y el perfil mantienen sus valores predeterminados desactivados; el
perfil no sobrescribe los ajustes manuales. sudo sigue disponible. Edge
sale del selector, pero las instalaciones `.dev` con el valor antiguo 3
conservan ese modo CPU hasta seleccionar otro. Así una preferencia Edge no
inicia inferencia neuronal por actualizar. Su caché sigue su retención normal.

Misma ruta `initW2xEx` → `processW2xEx` → ncnn 20260113, Vulkan FP32,
bloque 128, padding 10, sin tinta ni denoise adicional y un solo trabajo
simultáneo. Los ajustes manuales incompatibles no cambian estos parámetros.
La selección manual procesa a resolución nativa y aplica los límites del
perfil de 9 MP, memoria y textura. El perfil conserva su límite configurable,
umbral automático del 80 %, objetivos por viewport y segmentación Webtoon.

El grafo recibe y devuelve BGR normalizado; dentro del grafo, la red de
12 340 parámetros actúa en Y, con UV interpolado en bicúbico (a = −0,75),
clamp y reconstrucción BGR como en 1D. JNI conserva el tratamiento existente
del alfa por fuera del grafo. El decoder conserva el original si el bitmap
decodificado no está marcado como sRGB. No se añadió una conversión de color
al pipeline del lector. Las trazas agrupan transferencia, conversión,
inferencia y reconstrucción en el tiempo nativo: separarlas exigiría
instrumentar pases o sincronizar la GPU.

La revisión `artcnn-w1-c1` distingue pesos y reconstrucción cromática.
La clave incluye modelo, 2×, FP32, bloque, backend y WebP90; el perfil añade
modo, presupuesto y viewport. La caché existente distingue página y variante
o segmento. No cambia WebP90, la escritura atómica, la recuperación, la
propiedad de bitmaps ni la presentación neuronal. Los errores conservan el
original; no hay fallback hacia sudo. La pérdida de Vulkan no se provocó
durante estas pruebas.

## Activos, procedencia y licencia

Pesos de [ArtCNN](https://github.com/Artoriuz/ArtCNN), versión incluida por
[Anime4KCPP v3.2.0](https://github.com/TianZerL/Anime4KCPP/tree/v3.2.0) en
`core/include/AC/Core/Model/Param/ArtCNN.p`. MIT (João Chrisóstomo y TianZerL);
ambos avisos acompañan el modelo. No se incorporó el núcleo Anime4KCPP.
Ejecuté `python3 -I tools/ultralight/anime4kcpp_ncnn.py ArtCNN.p C4F16_DS 4 ArtCNN_C4F16_DS`
y `cmp` confirmó que ambos archivos son idénticos al par probado en 1D.

| Archivo | SHA-256 |
|---|---|
| `ArtCNN.p` | `92b2afddc2aa1ad749ce8ca4f59dabbb560c1bac54635dfdbb28f650f739d9d3` |
| `ArtCNN_C4F16_DS.bin` | `13513bf56cd723d930247b736648396ce58edb420b464652bdc6b9e99f2a9ea2` |
| `ArtCNN_C4F16_DS.param` | `9deaeb4d1e767866812efd1f0a1dae281b917c54d19a53af4313eed6721cb712` |

Los activos se empaquetaron solo en debug. Los 39 pares originales del
APK coinciden con los activos del árbol. No hay activos QNN ni SDK QNN
configurado; el APK conserva las bibliotecas genéricas del AAR existente,
que ArtCNN no utiliza. No se empaquetó Omni Mini V2.

## Fidelidad y tiempos

En Redmi Pad SE `xun`, Android 15 (`OS2.0.209.0.VMUMIXM`), comparé
la salida integrada con las referencias privadas de 1D. **Coincidencia
byte a byte** en PNG y WebP90 para las tres muestras; también entre el
WebP90 de inferencia directa y el archivo realmente guardado por el lector
en modo manual. La equivalencia conserva las mismas letras, contornos,
texturas y colores de las láminas de 1D; no es una nueva evaluación ciega ni
una inspección de la pantalla física. El perfil paginado puede guardar un
tamaño distinto mediante la política existente; esa salida no se compara
byte a byte contra la de 2×.

Medianas en caliente del fixture de lector (tres pasadas por muestra);
la fila Webtoon de esta tabla usa el fixture de 240 px para que la
comparación con 1D sea equivalente. La instrumentación confirmó Vulkan
fusionado, FP32 con storage y aritmética FP16 desactivados, y estado
térmico `NONE`.

| Muestra | Entrada → inferencia | Inferencia | Inicio → caché | Caché → dibujo | Original → mejorado (1D) |
|---|---|---:|---:|---:|---:|
| 1.webp, paginado | 728×1030 → 1456×2060 | 2,753 s | 3,719 s | 0,776 s | 4,479 s (sin referencia de lector) |
| 2.webp, paginado | 800×1132 → 1600×2264 | 3,319 s | 4,249 s | 0,729 s | 4,939 s (4,8 s) |
| 5-03, Webtoon | 700×2000 → 1400×4000 | 5,014 s | 6,308 s | 0,411 s | 6,749 s (6,7 s) |

Las diferencias de presentación en 2.webp y 5-03 son menores del 4 %.
PSS muestreada en caliente: 386–421 MiB en el fixture; 323–382 MiB en
inferencia directa. Los WebP90 ocupan 765 736, 378 364 y 417 044 bytes,
respectivamente. El CSV conserva las pasadas frías, calientes y los
resultados individuales.

## Webtoon real, precarga existente y decisión

Abrí dos capítulos locales de prueba con los ocho WebP autorizados en
`ReaderActivity` → `WebtoonViewer`, perfil automático, sin alterar la
precarga. Viewport físico **1200×1920 a 60 Hz** efectivos. Automatización
ADB: 14 gestos cada 5 s y 20 cada 3 s, cada gesto de 1510 px durante 1 s,
con dos retrocesos por tanda. Las capturas muestran el original visible
mientras se procesa y la sesión cruzó al segundo capítulo. Las cadencias
son las del ensayo, no un ritmo humano medido. El gesto inyectado tampoco
garantiza un desplazamiento exacto de una pantalla.

| Medida | ArtCNN | Original, mejora apagada |
|---|---:|---:|
| PSS de proceso muestreada | 412–997 MiB, ascendente | 284–506 MiB |
| Jank `gfxinfo` | 484/4899 (9,88 %) | 65/5219 (1,25 %) |
| Tiempo de fotograma p95 `gfxinfo` | 85 ms | 34 ms |
| Térmico | `NONE` | `NONE` |

El control repitió los gestos con proceso nuevo; las posiciones finales
divergieron y la PSS del control se obtuvo con `dumpsys meminfo`, frente
a `Debug.getPss()` en el diagnóstico. Los datos describen dos recorridos
reales y no aíslan el coste de ArtCNN, de la segmentación ni de la
retención de vistas. La tablet estaba conectada; el contador de carga
del recorrido ArtCNN no cambió y no sirve para atribuir consumo.

- **0/12** unidades elegibles con caché lista antes del primer dibujo
  según la definición del diagnóstico (solo unidades vistas con
  configuración inequívoca). Hubo 14 primeras imágenes originales,
  18 resultados guardados, 5 dibujos mejorados después del original,
  2 unidades canceladas y 5 eventos obsoletos `strip_revision_changed`.
  Una unidad se omitió por resolución suficiente. No se registraron
  errores ni pérdida del dispositivo Vulkan. Los 18 archivos guardados
  incluyen trabajo fuera de pantalla y no equivalen a cobertura.
- Cola: mediana 31,7 s (máximo 99,7 s, 21 intentos); inferencia: mediana
  8,70 s (18 completadas, mezcla de dimensiones); inicio→caché: mediana
  10,22 s. Los cinco resultados vistos llegaron 4,99–12,57 s después
  de su original. Las solicitudes obsoletas se observaron al sustituir
  tiras, no se atribuyen a un viewport desconocido: el dimensionamiento
  de esos segmentos registró 1200 px.
- El ancla y el zoom se verificaron con las regresiones de instrumentación,
  no fotograma a fotograma en el recorrido real. Hubo retrocesos y
  lecturas de caché, pero no se midió por separado una reapertura caliente.
  No se verificaron rotación en el lector completo ni 90 Hz.

**Decisión: mantener el release 63 y entregar solo `.dev`.** La calidad y
el coste aislado de 1D se conservan, pero las colas, el jank y la PSS
ascendente de Webtoon a ancho real no respaldan una versión estable.
La sesión de gestos duró unos 130 s, más preparación y exportación;
no se prolongó a 20–30 min con esa tendencia de memoria sin localizar.
Los cinco minutos de 1D corresponden al motor aislado y no validan
la estabilidad sostenida del lector. El siguiente paso es comparar
retención de bitmaps y desmontaje de tiras en recorridos repetibles
con perfil encendido y apagado, y repetir la prueba larga tras explicar
la diferencia. La falta de cobertura queda como referencia para 2A.

## Verificación y entrega

- Gradle con JDK 21, `-Pdist=local`: `:app:assembleDebug`,
  `:app:assembleDebugAndroidTest`, `:app:compileReleaseKotlin` y
  `:app:testDebugUnitTest` con `SeResolutionPolicyTest`,
  `EnhancementRecoveryTest`, `EnhancementDiagnosticsTest` y
  `QnnPrecisionPolicyTest`: **29/29 JVM**.
- Tablet `.dev`: **13 ejecuciones correctas**. Una de inferencia real,
  tres de lector, perfil FP32 con dimensiones impares, omisión en automático
  y restauración explícita, geometría y ancla Webtoon, tamaño almacenado,
  caché corrupta, reintento controlado y tres regresiones de zoom (perfil
  activo, desactivado y zoom diferido). La prueba de política comprueba
  identidad de caché y 2×. No se inyectaron errores de GPU ni se comprobó
  alfa con una muestra real transparente.
- APK exacto de las pruebas: `mihon-upscale-se-artcnn-dev-arm64-v8a.apk`,
  paquete `app.mihon.upscale.se.dev`, código 63, ABI arm64-v8a,
  SHA-256 `929a32a787e1cc89a6400caab42de3674da24d875a0be4e4b40b51c86412f203`.
  Firma V2 de `.dev`, certificado
  `a9ad690956aef95b3a2512f4be13ef47dd03b3cee038e74bf177b2ae1eb40679`.
  La copia de ese APK estaba en el mismo directorio temporal y no se
  conservó; el hash solo identifica el binario probado.
- El [CSV](artcnn-integration-se.csv) reúne mediciones por pasada, eventos
  anónimos del lector real y PSS del control. Las capturas y trazas
  completas se guardaron en un directorio temporal que se borró antes
  de archivarlas; el CSV es la única evidencia conservada de 1D.1.
- Instalar `.dev` con `adb install -r <APK>` o desde Archivos. En el lector,
  **Ajustes → Custom filter → Image enhancement → Redmi Pad SE →
  Automatic by resolution**. Para ArtCNN manual, elegir **Profile off**,
  **Vulkan** y **ArtCNN C4F16 DS 2×**. Apagar **Image enhancement** vuelve
  a los originales. No se sobrescribió ni se desinstaló la referencia.
