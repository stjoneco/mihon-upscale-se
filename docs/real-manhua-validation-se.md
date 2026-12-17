# 2B.1 — Validación de Edge con manhua real

Base: v1.3.24 (`b69635f62bc06add90e9780654a50b6ad3597dc0`); 2B
`8880123c42ed8731d230853bdeabccb2fc79ef33`. Configuración evaluada sin
cambios: Edge a resolución nativa en CPU, caché WebP95
(`fast3-edge-native-w95`), sustitución inmediata en paginado, Webtoon sin
cambios, desactivada por defecto y solo en `.dev`. Antecedentes:
[2B](cache-presentation-se.md), [3A.1](perceptual-restoration-se.md),
[3A](fast-restoration-se.md), [1C](model-benchmark-se.md).

## Conjunto autorizado

Ocho archivos locales del usuario, leídos sin modificar desde su carpeta
de descargas. No están en Git ni en el APK; se copiaron a la caché privada
de `.dev` durante las pruebas y se borraron al terminar. Todos son WebP
VP8 simples (un único chunk `VP8 `), RGB opacos y sin animación ni perfil.

| Archivo | SHA-256 (prefijo) | Tamaño | Dimensiones | Proporción | Ruta del lector |
|---|---|---:|---|---:|---|
| 1.webp | `535302a18f03ad6c` | 209 208 B | 728×1030 | 1,41 | página única |
| 2.webp | `95aecbd3cf8c3961` | 113 796 B | 800×1132 | 1,42 | página única |
| 3.webp | `236d3aad47bc3e55` | 279 546 B | 800×3869 | 4,84 | 2 segmentos 800×1934/1935 |
| 4.webp | `9a734476b8d6b173` | 945 764 B | 899×11655 | 12,96 | 6 segmentos 899×1942–1945 |
| 5.webp | `1923239e84343bfe` | 612 436 B | 700×8000 | 11,43 | 4 segmentos 700×2000 |
| 6.webp | `be3d9eef6e03dd72` | 340 862 B | 1600×2262 | 1,41 | página única, **omitida** (`fast_texture_limit`, lado > 2048) |
| 7.webp | `aa3855375a77a741` | 1 052 030 B | 800×15000 | 18,75 | 8 segmentos 800×1875/1876 |
| 8.webp | `363cb1f955d4db64` | 642 992 B | 800×15000 | 18,75 | 8 segmentos 800×1875/1876 |

Los hashes completos están en el ZIP local de evidencias. La
segmentación es la real del lector: `ImageUtil.splitTallImageForReader`
(alto > 3× ancho y más de una parte de ~3840 px; segmentos ≤ 2000 px,
recodificados como JPEG calidad 100 por el propio lector) produce las
variantes `webtoon_seg_N` que Edge recibe. 30 de 31 unidades caben en los
límites de Edge; 6.webp se conserva original por diseño. Ninguna tira se
redujo de altura.

## Calidad aparente de las fuentes

Clasificación hecha sobre los originales, antes de mirar Edge:

| Archivo | Tipo | Observación |
|---|---|---|
| 1 | **degradada** | Baja resolución, contornos blandos, irregularidades de compresión junto a líneas. |
| 2 | resolución baja, limpia | Arte digital suave; texto sobre fondo texturado, bien legible. |
| 3 | resolución baja, limpia | Línea definida; líneas de velocidad y desenfoque **intencionales**. |
| 4 | resolución baja, limpia | Línea definida; paneles con viñeteado y rayas de movimiento intencionales. |
| 5 | resolución baja, limpia | 700 px; textura de grano y líneas de barrido **intencionales** (efectos). |
| 6 | **control limpio** | 1600 px de ancho, nítida; el visor la reduce. |
| 7 | resolución baja, limpia | Escenas oscuras y pictóricas; brillos y texturas del dibujo. |
| 8 | resolución baja, limpia | Arte digital limpio, texto nítido. |

Siete fuentes tienen 700–899 px de ancho y el visor las amplía 1,3–1,7× a
1200 px; ninguna salvo la 1 muestra artefactos visibles a tamaño nativo.

## Método visual

- **A** original decodificado, **B** Edge antes de codificar (PNG),
  **C** Edge tras WebP95 y nueva decodificación. Todo calculado en la
  tablet con el código de la app (`validateRealPages`).
- Lectura normal: ventanas de cada segmento equivalentes a 600×400 px de
  pantalla con el ancho de lectura de 1200 px (ancho de origen/2 ×
  ancho/3), con el mismo encuadre y escala bilineal para A y C. Por cada
  segmento se tomó la ventana donde Edge cambia más y otra de cambio
  mediano (selección automática y reproducible; coordenadas en el ZIP).
- Comprobación secundaria: el globo de texto más denso de seis segmentos,
  ampliado 3× por vecino más próximo, A/B/C lado a lado.
- Medidas complementarias por segmento: porcentaje de píxeles cambiados,
  cambio medio y máximo, PSNR de Edge frente al original y de WebP95
  frente a Edge, y ganancia de energía de gradiente (Sobel²) global y en
  el globo de texto. No son puntuaciones de calidad.
- Revisé las láminas generadas. Las vi en la escala en que me las
  presenta la herramienta; no vi la pantalla física de la tablet.

## Evaluación de Edge

| Archivo | Píxeles cambiados | Energía de gradiente (Edge / tras WebP95) | En texto | Resultado a tamaño de lectura |
|---|---:|---:|---:|---|
| 1 | 18,7 % | +1,8 % / +1,5 % | — | Sin diferencia perceptible |
| 2 | 11,7 % | +3,3 % / +2,9 % | +0,8 % | Sin diferencia perceptible |
| 3 | 10,5–10,8 % | +3,7–3,8 % | +0,4 % | Sin diferencia perceptible |
| 4 | 4,8–10,5 % | +1,3–4,5 % | +0,6 % | Sin diferencia perceptible |
| 5 | 4,9–10,6 % | +1,4–1,7 % | +0,2 % | Sin diferencia perceptible |
| 6 | (omitida) | +1,6 % si se aplicara | — | Original conservado: correcto para un control limpio |
| 7 | 1,6–12,9 % | +0,5–4,4 % | +0,1 % | Sin diferencia perceptible |
| 8 | 2,5–7,2 % | +0,5–4,4 % | +0,1 % | Sin diferencia perceptible |

Por diseño, Edge nunca mueve un píxel más de 7 niveles (máximo medido: 7)
y la diferencia media frente al original es de 0,06–0,86 niveles. El
PSNR de Edge frente al original es de 41–53 dB.

**Observación visual (de la IA):** en las 14 láminas de lectura no pude
distinguir A de C en ninguna imagen: texto de globos y títulos, ojos y
cabello (3, 5), estatua y follaje (2), cables y edificios (4), cristal y
ciudad (7, 1), suelo y vestidos (8). Tampoco en los globos ampliados 3×
distingo A, B y C. No vi halos, cambios de color, banding, deformación de
letras ni amplificación del grano o las líneas de barrido intencionales
de 5 y 7. En 3A.1 y 2B describí en 1.webp «trazos algo más oscuros» a
partir de recortes; con este protocolo, al tamaño de lectura, no lo puedo
reproducir. Las métricas son coherentes: en texto Edge sube la energía
de gradiente solo un 0,1–0,8 %, y la mayor parte de su efecto cae en
texturas.

**WebP95:** conserva el 80–95 % de la pequeña ganancia de gradiente;
su error frente a Edge (44–53 dB) es del mismo orden que el propio cambio
de Edge. Sin diferencia visible entre B y C.

**Interpolación del visor:** a 1200 px el escalado bilineal de 1,3–1,7×
domina la nitidez percibida; Edge, que actúa a resolución nativa, queda
por debajo de ese efecto.

Recuento: **0 con mejora útil, 7 sin diferencia perceptible, 0 con
regresión**, y 1 omitida correctamente (control limpio). Con 1 imagen
degradada, o con las 7 de baja resolución si se cuentan como degradadas,
el porcentaje de mejora útil es 0 %, frente al 60 % exigido.

## Rendimiento en la tablet

Redmi Pad SE `xun`, Android 15, `.dev`. Kernels: medianas de tres
pasadas calientes por segmento (en ms).

| Archivo | Unidades | Decodificar | Edge por unidad | Edge total | WebP95 por unidad | WebP95 vs. original |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 1 | 27 | 127 | 127 | 261 | 328 KB / 209 KB |
| 2 | 1 | 20 | 146 | 146 | 240 | 194 / 114 KB |
| 3 | 2 | 22 | 246 | 492 | 411–420 | 612 / 280 KB |
| 4 | 6 | 19–27 | 264–275 | 1613 | 367–495 | 1925 / 946 KB |
| 5 | 4 | 19–21 | 208–215 | 843 | 342–385 | 1108 / 612 KB |
| 6 | omitida | 69 | (539) | — | (875) | — |
| 7 | 8 | 12–22 | 216–233 | 1781 | 252–405 | 1903 / 1052 KB |
| 8 | 8 | 12–19 | 217–224 | 1766 | 243–348 | 1334 / 643 KB |

Releer el WebP95 cuesta 22–59 ms por unidad. La caché ocupa 1,6–2,1
veces el archivo original.

Lector (fixture existente, cuatro pasadas calientes, ms):

| Caso | Edge | Hasta caché | Caché→dibujo | Original→mejorado |
|---|---:|---:|---:|---:|
| 2.webp paginado | 146 | 419 | 145,5 | 549,5 |
| Segmento 899×1942 (4) Webtoon | 277 | 780,5 | 216,5 | 1018 |
| Segmento 800×1875 (8) Webtoon | 230 | 567,5 | 134 | 717 |

Por segmento, Webtoon tarda 0,7–1,0 s en mostrar el resultado; una tira
de 8 segmentos tarda la suma, ~5–6 s de trabajo en serie. La ejecución con
el segmento de 7 tenía las mismas dimensiones y su directorio de salida
fue sobrescrito por el de 8; solo queda la de 8.

## Lectura Webtoon continua

Sesión automatizada de 301 s con los 28 segmentos reales (3, 4, 5, 7 y 8)
en orden, uno cada ~1,5 s, y cada quinto enlace volviendo a un segmento
de tres posiciones atrás. El fixture es un `ReaderPageImageView` de
Webtoon en un `ScrollView` de 240 px de ancho, no el `WebtoonViewer`
completo: no mide la precarga ni el desplazamiento real, y la cadencia
no es la del usuario.

- **161 segmentos nuevos y 40 retrocesos**, sin fallos, cancelaciones ni
  resultados obsoletos; altura y `scrollY` conservados en la sustitución.
- Original visible en p50 140,5 ms / p95 162 ms desde la asignación.
- Edge p50 229 / p95 269 ms; caché lista 626,5 / 780 ms; original→mejorado
  **868,5 / 1072 ms**; 161/161 mejorados antes de 1,5 s desde la asignación.
- Los 40 retrocesos se sirvieron desde caché sin volver a filtrar:
  mejorado en 408 ms de mediana (máx. 439).
- Cobertura antes de visualizar: **0/161**; el trabajo fue bajo demanda.
  La precarga existente no se midió porque el fixture no la ejecuta.
- PSS muestreada 398–501 MiB (mediana 455), más que con páginas de
  600×900 (330–392) por segmentos de ~1,5 MP. Estado térmico `NONE`;
  batería 36,2 °C, estable y conectada. `gfxinfo` a mitad: 693 frames,
  3,46 % janky, p95 16 ms. El visor seguía en 60 Hz efectivos; no se
  validó 90 Hz.

El primer intento de la sesión se detuvo en el primer retroceso por un
defecto del fixture (esperaba un dibujo de la vinculación anterior); se
corrigió el fixture y se repitió completo.

## Estabilidad

En `.dev`, todas correctas: clave por códec y escritor sin pérdida exacto,
receta Edge, cancelación entre pasadas, aislamiento de claves neurales,
sustitución inmediata con zoom, zoom durante la sustitución con perfil SE
desactivado y activo, zoom diferido, pliego por mitades, omisión de PNG,
Webtoon SE (altura y ancla), restauración explícita SE, caché corrupta,
reintento, filtro desactivado (sin solicitudes), cancelación con
reemplazo y error de E/S del escritor. Ninguna inicializó ncnn. La
instalación de referencia (código 60) no se modificó.

## Decisión

**C — Calidad insuficiente.** Edge es estable, rápido y no causa
regresiones, pero en siete páginas reales nuevas no produce una
diferencia perceptible a tamaño de lectura, y la que se describió en
1.webp no se reproduce con este protocolo. Las fuentes del usuario son
mayoritariamente limpias a resolución nativa; su limitación es la
resolución frente a la pantalla, y una mejora de nitidez nativa de ±7
niveles no la compensa. Publicarla añadiría ~0,6–1 s de trabajo,
y 1,6–2 veces de almacenamiento sin beneficio visible.

**No se publica la versión 64.** El release sigue en 63. Edge queda como
prototipo de `.dev`, desactivado por defecto; no se diseñó otro filtro.

Recomendación: cerrar la línea de restauración CPU de nitidez. Si se
quiere una mejora visible en estas fuentes, tiene que venir de un
escalado de calidad a 1200 px, es decir, de la vía neuronal selectiva.
En este hardware solo es viable preparando los segmentos antes de
verlos (planificación de 2A). Antes de invertir en 2A conviene comprobar,
sobre estas mismas páginas, si sudo UltraCompact produce una diferencia
visible a tamaño de lectura. Si no la produce, la versión 63 sin mejora
es la opción correcta.

## Archivos y pruebas

- Solo cambia `ReaderEnhancementCompletionTest.kt`: `validateRealPages`
  (segmentación real, Edge, WebP95 y tiempos por segmento) y el modo
  `realscroll` de `benchmarkFastReader` (segmentos reales en serie y
  retrocesos). El código de producción no cambia, así que no hay APK nuevo.
- Gradle (JDK 21, `-Pdist=local`): `assembleDebug` y
  `assembleDebugAndroidTest` correctos.
- [CSV](real-manhua-validation-se.csv): 31 filas de segmentos y 176 de
  lector, sin píxeles ni rutas al contenido. Imágenes, láminas y trazas en
  un archivo local privado (`mihon-se-2b1-evidencia-local.zip`), no publicado.
