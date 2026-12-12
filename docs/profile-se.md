# 1A — Perfil Redmi Pad SE

Base `v1.3.24` (`b69635f62bc06add90e9780654a50b6ad3597dc0`), sobre
0A `d4c241957781651f05f7145dc0753fb99b43610b` y
0B `31be642b588c32511faba5740b34ff5844df1795`.

## Uso y reversión

Instala **Mihon Upscale SE 1.3.24-se-profile** (código 62) desde Archivos
como actualización. En el lector, abre **Ajustes → Filtros**, activa
**Image enhancement** y elige **Redmi Pad SE**:

- **Automatic by resolution:** decide solo si una ampliación tiene sentido.
  Usa la calidad del contenido para decidir tú si hace falta restauración.
- **Explicit restoration:** solicita el modelo también para fuentes de
  resolución suficiente; vuelve a **Automatic** cuando no lo necesites.
- **Profile off:** vuelve a tus ajustes manuales. **Image enhancement** apagado
  impide todo procesamiento, con independencia del perfil elegido.

El preset opcional usa el Real-ESRGAN animevideov3 2× ya incluido, Vulkan en
la ruta FP32 existente, bloque 128, sin reducción de ruido adicional y sin
filtro de tinta. No solicita almacenamiento, empaquetado ni aritmética FP16.
ncnn sigue detectando capacidades en ejecución. En la unidad de prueba el
Adreno 610 anuncia FP16 empaquetado, pero no almacenamiento ni aritmética.
Los ajustes manuales, precarga y concurrencia no se sobrescriben.

El motor neuronal de este perfil no ofrece un modo 1×. Restaurar a tamaño
nativo ejecuta primero 2× y reduce la salida después; esa reducción no
abarata la inferencia. No se añade otro motor para cubrir este caso.

## Criterios de resolución

- Se captura el área medida en píxeles físicos, descontando el padding del
  visor. En una doble se usa el ancho de una mitad; en Webtoon se usa el ancho
  disponible, independiente de la altura de la tira. Se consideran los ajustes
  dentro del marco, llenar, ancho, alto y tamaño original. No se usan el zoom
  transitorio ni los dp. Para ajuste inteligente/personalizado, o una precarga
  sin visor medido, se conserva el objetivo 2× nativo, sujeto a los límites
  del perfil, sin aplicar un preescalado a la fuente. Su caché queda separada:
  una precarga sin viewport puede acabar sin reutilizarse cuando llegue el
  tamaño real.
- En automático se conserva el original si su ancho alcanza el **80 %** del
  ancho previsto. Es una hipótesis para evitar inferencia cerca del tamaño
  nativo, no una valoración de nitidez. Para una visualización prevista de
  1200 px, 400→800, 600→1200, 720→1200 y 800→1200 en paginado; 1000,
  1200 y 1440 conservan el original. No se amplía después de la inferencia ni
  se reduce por debajo del ancho de entrada. Se usan 600/900/1200/1600/1920
  como referencias de salida: se adopta la inferior si queda a ≤10 % del
  destino, sin imponerla si el hueco es mayor.
- Para las tiras, se reutilizan los segmentos existentes. La salida de cada
  segmento conserva exactamente ambas dimensiones nativas o las duplica:
  un segmento automático de 720 px puede conservar 1440 px para que todas
  las alturas de una tira mantengan la misma proporción. Una pieza de
  800 × 10000 que llega sin segmentar queda original si excede el presupuesto;
  jamás se comprime toda la tira a la altura de pantalla.
- El límite elegible de **4/6/9 MP** se comprueba contra la salida 2×
  intermedia, además del límite de textura. Un cálculo conservador incluye
  bitmap original, auxiliares en memoria y bloque 128, y lo compara con un
  tercio del `maxMemory()` del proceso. Es una estimación, no una medición
  de pico nativo. Se mantienen las protecciones existentes frente a memoria
  insuficiente. Las páginas que no se procesan solo necesitan una decodificación
  muestreada en la solicitud de fondo; la imagen del visor permanece intacta.
- Caché SE: revisión de política, modo, presupuesto, área de viewport en pasos
  de 60 px físicos y tipo de ajuste, más la clave de configuración existente
  (modelo, escala, precisión, etc.). La variante de página sigue en su campo
  previo. El tamaño de salida se deriva de esos datos y de la fuente original.
  Cambiar de modo o de ventana no reutiliza marcadores incompatibles. No se
  borran archivos al cambiar de perfil ni se altera WebP o la publicación
  atómica.

## Comprobación sin ordenador

En un capítulo local de prueba, ejecuta una sesión de [diagnóstico](diagnostics-se.md)
para cada modo. Prueba una página 600 × 900 y una de 1200 × 1800; compara
**Automatic** y **Explicit restoration** en esta última. En Webtoon desplázate
por una tira larga, revisa el ancla tras la sustitución, gira la tablet, amplía
una página y vuelve a abrirla para observar la recuperación de caché. Al
exportar, `RESOLUTION` contiene dimensiones de fuente, destino y motivo;
`PREPARED`, `PROCESSED`, `SAVED` y `ENHANCED_DRAWN` mantienen sus significados.

El procedimiento de [compilación SE](build-se.md) conserva la clave y los APK
de referencia. Para deshacer la prueba, selecciona **Profile off**. Si se
recompila un `git revert` para actualizar una instalación con código 62,
debe usarse la misma clave y un `versionCode` superior para conservar datos.
