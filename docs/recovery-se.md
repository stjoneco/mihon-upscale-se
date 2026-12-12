# 1B — Recuperación sin interrumpir la lectura

Base: `v1.3.24` (`b69635f62bc06add90e9780654a50b6ad3597dc0`),
0B `31be642b588c32511faba5740b34ff5844df1795` y
1A `c7328cde599ed79a10786fa8ff0917029ff95603`.

En 0B/1A, varios retornos de JNI sin resultado, errores de inicialización,
problemas de memoria y límites deliberados podían producir el mismo `.skip`
vacío. También se podía volver a solicitar una página repetidamente desde el
visor si el trabajo terminaba sin publicar un archivo. Y una lectura fallida
podía borrar por nombre una versión de caché recién reemplazada.

## Política

| Resultado | Tratamiento |
| --- | --- |
| Éxito | WebP válido publicado atómicamente; el CSV distingue guardado, asignación y dibujo. |
| Omisión deliberada | Marcador `.skip-v2` tipado: resolución suficiente, umbral configurado, píxeles o límite de textura. |
| Incompatibilidad confirmada | Marcador `.skip-v2` tipado para la misma configuración y variante: combinación backend/modelo o backend NPU no disponible. |
| Fallo temporal recuperable | Un reintento para la misma página, configuración y variante en la generación actual. |
| Presión de memoria o fallo desconocido | Original y sin reintento inmediato; puede reconsiderarse en otra generación o con la acción manual. |
| Caché inválida | Se descarta únicamente la copia procesada comprobada. El original permanece disponible; una regeneración usa el mismo presupuesto de reintento. |
| Cancelación o resultado obsoleto | Sin marcador. No se instala un resultado de otro visor, configuración o generación. |

El registro de fallos está acotado a 512 entradas por generación y no se
escribe en disco. El observador existente puede programar el reintento tras
un mínimo de 750 ms si la página sigue en el rango relevante. El trabajador
no espera ni se crea otra cola. Un retorno JNI genérico sin causa verificable
se trata como desconocido. No se intenta interceptar un cierre nativo fatal.

El `.skip` anterior no se consulta ni se migra. Los WebP válidos siguen
teniendo la misma clave. El marcador nuevo contiene la categoría y el motivo
y solo se publica si corresponden a una omisión o incompatibilidad.

Una lectura defectuosa no borra el original ni una copia procesada nueva que
haya sustituido a la que se leyó. Si falla el dibujo, solo se invalida la
copia cuya identidad coincide con la leída. En una composición sin esa
evidencia, se restaura el original sin borrar por hipótesis. En Webtoon la
restauración sigue usando el visor de tiras.

## Comprobación en la tablet

1. Instala el APK 63 desde Archivos → **Actualizar**. Abre un capítulo local
   de prueba y selecciona el modo de mejora en **Ajustes del lector → Filtros**.
2. Activa **Show processing status**. Si se detiene la recuperación de una
   página y aparece **Retry enhancement**, toca ese estado para reconsiderarla.
   La acción está disponible donde se muestra el estado individual, no en los
   indicadores de cada mitad de una doble. Cambiar de capítulo o configuración
   también abre una nueva evaluación; no borres la caché general.
3. Avanza y retrocede durante un procesamiento. Repite con Webtoon y con
   restauración explícita tras una omisión automática por resolución.
   La imagen original debe seguir visible.
4. Con el [diagnóstico](diagnostics-se.md) activado, exporta el CSV. `OUTCOME`
   identifica categoría, motivo y contador; `RETRY` identifica el reintento
   programado y su recuperación. `ENHANCED_DRAWN` sigue siendo independiente
   de `SAVED`. Un fallo no implica que la página se mostrara mejorada.

La prueba de zoom investigada es
`ReaderProcessedSwapTest.zoomDuringDrawingOnlyRemovesOutgoingImageAfterTheDrawReturns`.
Pasó en 0B y en una instalación limpia de 1A en la Redmi Pad SE; los
timeouts previos de 1A no quedaron aislados. El fixture inyecta un archivo
con la clave manual previo a un binding real, por lo que ahora explicita
que el perfil SE está apagado y restaura la preferencia después. No se
alteran la transición ni los tiempos de espera de la prueba.

Usa la misma clave según [la guía de compilación](build-se.md). Para
revertir en una instalación ya actualizada, conserva la clave y recompila
el revert con un `versionCode` superior a 63.
