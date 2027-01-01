# Changelog

## [2.2.0-review.1.dev.75]

- Added scoped, bounded client storage for photo displays, album previews and local video conversions. Manage it from F6 and reuse decoded covers within a world.

## [2.2.0-review.1.dev.74]

- Readable clip titles and authors, F7 local rename, server library rename and short codes. Reuse prepared playback tracks and thumbnails within bounded caches.

## [2.2.0-review.1.dev.73]

- Added optional 4K camera archives and visible wall tiles, a local photo album, editing, camera and color presets, card paging and exhibition ordering. Update Paper and Java clients together. Review server limits before enabling larger archives.

## [2.2.0-review.1.dev.72]

- Fit wall photos inside 16×16 blocks. Use the new maximum-size button or /minemories size max to scale proportionally.
- Handle corner clicks, projection targeting, overlap and visibility on large walls. Existing sizes and permissions are retained. Update Paper and the Java client for HD display. Older clients keep the fallback preview.

## [2.2.0-review.1.dev.71]

- Keep native crop detail on FCL, Pojav and MobileGlues within the memory budget. Show expected dimensions and use area weighting when reducing the frame.
- Refine fallback focus sampling. Add optional detail enhancement and scene-dependent tone and color for natural AUTO. Linear DNG, F2 and video remain unchanged.
- Upgrading from dev.70 only requires the matching Java client mod. Protocol, upload limits and server data are unchanged.

## [2.2.0-review.1.dev.70]

- Redesigned the MIRA body and rear display with a live LCD, parameter banks, a wheel and a directional pad.
- Switched to battery and card accounting, direct review and optional printing. Existing negatives can be redeemed once for free.
- Added local Linear DNG and PNG export (both by default). RAW data stays on the device. Update Paper, the client and the resource pack together.

## [2.2.0-review.1.dev.69]

- Added a player newspaper, timed photo and clip capsules, weekly anonymous photo contests and touring exhibitions.

## [2.2.0-review.1.dev.68]

- Added looping wall frames, instant print gifts, local camera references, split comparisons and blended exposures.

## [2.2.0-review.1.dev.67]

- Added short camera slides, orbit arcs, visible subject tracking, focus pulls and time-lapse capture.

## [2.2.0-review.1.dev.66]

- Estimated remaining upload time from negotiated repeat packets, HD fragments and resume offsets. Added a photo queue indicator.
- Prevented backwards playback during clock corrections, premature loop wraparound and alternating cached resolutions. Requested fresh frames after resource reload.
- Added a server-to-client playback simulation for mixed quality, late joins, jitter and pause recovery.

## [2.2.0-review.1.dev.65]

- Improved scheduling for multiple viewers, recovered missing paused frames, reused static frames and backed off after unsuccessful quality upgrades.
- Preserved gallery order during print checks and stopped shows using invalidated prints. Reused cover textures and checked frame dimensions when loading video tracks.
- Reserved upload credit for pending photo chunks and limited repeated video pauses between packets.

## [2.2.0-review.1.dev.64]

- Added a personal video library with thumbnails, duration, storage usage and public playback. Gallery hosts can queue up to eight photos and clips on a wall.
- Added exact frame reuse during first playback and per-viewer decode budgets. Older clients keep their existing delivery formats. New shots store the photographer UUID for exhibition checks.

## [2.2.0-review.1.dev.63]

- Added experimental 720p projection behind `camera.projection-720p` (off by default). Ctrl+Y selects quality on supported servers. The default remains 360p.
- Added bounded two-packet frames, whole-frame resume, budget-aware tier selection and faster pixel conversion. Kept 360p and 180p copies for older viewers.

## [2.2.0-review.1.dev.62]

- Added 360p projection with 180p fallback, region updates, in-memory loop caching and load-sensitive delivery. 720p remains unavailable.

## [2.2.0-review.1.dev.61]

- Adapted upload pacing to round-trip delay and server load. Added progress, pause, cancellation and opt-in clip resume.

## [2.2.0-review.1.dev.60]

- Shared one byte budget across photo and clip uploads, including photo retries from the fallback timer. Optimized JPEG Huffman tables at the existing quality settings.
- Added optional lossless repeat runs for identical consecutive projection frames. Older peers continue sending individual frames. Local originals and stored formats are unchanged.
- Added CI payload comparisons and concurrent upload simulations. No live network measurements.

## [2.2.0-review.1.dev.59]

- Added a separately craftable MIRA C cinema camera with a dedicated model, video-first controls and a photo switch. MIRA 01 and 02 retain recording.
- Added smooth, linear and stop-at-mark moves, plus optional 1.85:1 and 2.39:1 mattes in previews and saved clips. Existing recording permissions and limits apply.
- Added dev.58 storage rollback and asset checks. No live playtest or public release.

## [2.2.0-review.1.dev.58]

- Journal commission payouts. Operators can review interrupted deliveries and authorize the original recipient to recover a reward after midnight. Added `minemories.admin.payout` (OP by default).
- Synchronize viewers before distributing projection frames in rounds. Stop playback on exit and show server transmission metrics in the status command.
- Exercise simulated projection load, concurrent payouts and storage rollback against dev.56 and dev.57 in CI. No live playtest or public release.

## [2.2.0-review.1.dev.57]

- Added server-verified wildlife assignments, scoring and configurable in-game rewards. Commissions settle after delivery.
- Reuse projection packets per tick and verify storage upgrades and rollback against dev.56. Include notices and a release inventory.
- New configurations disable automatic server capture sharing and coordinate disclosure by default. Explicit settings are preserved. This development build has not been playtested or published.

## [2.2.0-review.1.dev.33]

Versión de desarrollo, no publicada. Mejora la compatibilidad con Bedrock y controles táctiles: los menús de la cámara aceptan el toque por ranura del inventario en lugar de depender del tipo LEFT/RIGHT; los jugadores sin el mod Java pueden disparar con un segundo toque o usar `/minemories shoot` y `/minemories capture`. El disparo táctil fuerza la ruta de captura de Paper. Se añade una prueba del intervalo de toque y se conserva la ruta del protocolo de la pantalla trasera Java. Pendientes la validación real de Bedrock, la calidad y el rendimiento.

## [2.2.0-review.1.dev.32]

Versión de desarrollo, no publicada. El disparador rojo de la pantalla trasera recibe el clic izquierdo con prioridad y también responde a Intro. Se oye un clic al pulsarlo y el botón indica si espera confirmación. El cliente procesa las confirmaciones y autorizaciones que llegan antes de lo previsto. Paper avisa si la sesión ha caducado. Actualiza Paper y el cliente Java juntos. Pendiente de verificación en juego.

## [2.2.0-review.1.dev.31]

Versión de desarrollo, no publicada. Las fotos en mano, los marcos, los mosaicos y el visor pueden cargar imágenes en color desde el archivo del servidor. Las copias individuales alcanzan 1024×1024 y conservan el revelado y el borde. Mejora la reducción de imágenes grandes y la visualización de fotos de pared. Actualiza Paper y el cliente Java juntos. Pendiente de verificación en juego.

## [2.2.0-review.1.dev.30]

Versión de desarrollo, no publicada. En primera persona, el clic derecho y la apertura automática de la cámara comparten una sola solicitud. El visor antiguo ya no se adelanta al cambiar de ranura. Mantener pulsado el botón no repite la solicitud y soltarlo no dispara. Tras cerrar con Esc, otro clic derecho vuelve a abrir la pantalla trasera. Se conservan la carga de película al agacharse, la tecla R y la compatibilidad con servidores antiguos. Actualiza Paper y el cliente juntos. Pendiente de verificación en juego.

## [2.2.0-review.1.dev.29]

Versión de desarrollo, no publicada. La cámara prioriza UHD cuando hay memoria disponible y recuerda el tamaño elegido. Se calibra la orientación de la captura y se compara con el visor. La tecla O permite fijarla y el laboratorio permite girar el negativo 180°. La vista previa alcanza 1280 píxeles. Las fotos de pared se adaptan a la proporción del archivo, con tamaños recomendados, ajuste manual y más detalle de cerca. Actualiza Paper y el cliente juntos. Pendiente de verificación en juego.

## [2.2.0-review.1.dev.28]

Versión de desarrollo, no publicada. Se corrigen los clics rápidos en los diales, la cuadrícula oculta y los controles tras arrastrar la imagen. El modo y el tamaño admiten ambos botones y la rueda. La pantalla trasera indica si el servidor acepta el disparo o si falta equipo. Al volver del panel se conserva el encuadre. Actualiza Paper y el cliente juntos. Pendiente de verificación en juego.

## [2.2.0-review.1.dev.27]

Versión de desarrollo, no publicada. La pantalla trasera añade 4320p para tomas individuales (7680×4320 en 16:9). Una sola imagen se lee en franjas con un búfer de color de hasta 16 MiB. Se comprueban los límites de textura y el margen estimado de memoria Java antes del disparo. Las composiciones mantienen HD/UHD y no cambian los límites de envío. Pendientes las pruebas en juego y las mediciones de memoria.

## [2.2.0-review.1.dev.26]

Versión de desarrollo, no publicada. El horquillado captura cuatro fotogramas alineados: referencia, dos mediciones a media intensidad y una toma para sombras. Las mediciones usan mapas de luz RGBA16F independientes calculados con los parámetros iniciales. Solo se recuperan diferencias compatibles con la iluminación adicional previa al recorte. El destino de la escena sigue siendo RGBA8; no es HDR universal. Pendientes la validación en juego y las mediciones de coste.

## [2.2.0-review.1.dev.25]

Versión de desarrollo, no publicada. En la foto final, el desenfoque de fondo con radio de muestreo de 4 a 24 píxeles integra toda la abertura en luz lineal en lugar de muestrear anillos dispersos. La integración excluye al sujeto enfocado, el cielo y las superficies de profundidad incompatible. El visor conserva la aproximación rápida. Pendientes las pruebas en juego y las mediciones de rendimiento.

## [2.2.0-review.1.dev.24]

Versión de desarrollo, no publicada. En la foto final, los primeros planos desenfocados cubren parcialmente los bordes del fondo visible según la abertura de seis, siete o nueve palas. La mezcla se realiza en luz lineal tanto en las fotos normales como en los negativos de 16 bits. No se reconstruyen las zonas ocultas ni se modifica el visor en tiempo real. Pendientes las pruebas en juego y las mediciones de coste.

## [2.2.0-review.1.dev.23]

Versión de desarrollo, no publicada. El cuarto oscuro y el PNG final de las composiciones parten del RGB lineal de 16 bits. La medición, el desenfoque, la óptica, la exposición y el balance de blancos preceden a la compresión de altas luces del horquillado. El JSON local separa la toma de los ajustes finales. No recupera información recortada en todas las tomas. Pendientes la validación en juego y las mediciones de rendimiento.

## [2.2.0-review.1.dev.22]

Versión de desarrollo, no publicada. La reducción de ruido y el horquillado del mapa de luz reproyectan cada muestra sobre la primera toma con la proyección de renderizado y la profundidad de cada fotograma. Se descartan las zonas ocultas o incompatibles y se cancela la captura si hay menos de un 50 % de coincidencias. Las estelas, la exposición lenta y la doble exposición conservan el movimiento. Pendientes las pruebas en juego y las mediciones de coste.

## [2.2.0-review.1.dev.21]

Versión de desarrollo, no publicada. El disparo desde la pantalla trasera usa un destino independiente HD/UHD, siete formatos y punto AF/medición seleccionable. Exposición lenta, estelas, reducción temporal, doble exposición y horquillado del mapa de luz usan fotogramas distintos. Ampliación de la vista previa, ajuste de temperatura y exportación local de composiciones en PNG lineal de 16 bits y DNG simulado. No es HDR universal ni RAW de sensor. Pendiente de validación en juego, editores externos y mediciones comparativas.

## [2.2.0-review.1.dev.20]

Versión de desarrollo, no publicada. La pantalla trasera 2D se abre en primera persona al confirmar Paper la cámara en la mano principal. El visor central muestra la escena en directo. El ratón ajusta los 16 controles, gira la vista lentamente y permite alternar con el visor a pantalla completa. El disparador y el acceso al equipo son independientes del gesto de arrastre. Mensajes opcionales 19/20 del protocolo 6. Sin renderizado independiente a 1080p todavía. Pendientes las pruebas en el juego.

## [2.2.0-review.1.dev.19]

Versión de desarrollo, no publicada. Los once pasos focales tienen límites de apertura y enfoque mínimo. El panel y el visor muestran los límites; el visor avisa si el sujeto está demasiado cerca. El revelado usa muestreo de seis, siete o nueve palas, distorsión, aberración cromática y viñeta opcional según la óptica. Se conservan el protocolo 6 y los identificadores anteriores. Los objetivos de 50 y 85 mm abren hasta F2. Pendientes las pruebas en el juego.

## [2.2.0-review.1.dev.18]

Versión de desarrollo, no publicada. Visor y disparo comparten la conversión de profundidad invertida. El cielo ya no se interpreta como un objeto en el plano lejano y el AF-C sin sujeto central no enfoca un objeto lateral. Se evita la lectura de profundidad cuando no hay desenfoque. En el laboratorio, A muestra el original sin desenfoque; B y la exportación miden el PNG original antes de aplicar la óptica y el revelado. Pendiente de pruebas en el juego.

## [2.2.0-review.1.dev.17]

Versión de desarrollo, no publicada. El visor Java procesa color y profundidad en la GPU para previsualizar exposición, balance de blancos, filtros, película y desenfoque. La vista profesional resalta los bordes enfocados; la vista simple conserva la medición. El disparo toma el fotograma original antes de que el HUD 3D pueda borrar la profundidad. F2 conserva su ruta. Si falla el visor se mantiene la imagen original. Pendientes las pruebas visuales y de rendimiento en el juego.

## [2.2.0-review.1.dev.16]

Versión de desarrollo, no publicada. Los nuevos murales sin marco solicitan JPEG del archivo local de Paper. Se comprueban permisos, seguimiento y visibilidad, se recorta en segundo plano y se limita el envío con los mensajes opcionales 17/18 del protocolo 6. El cliente usa texturas dinámicas compartidas con memoria limitada y conserva la vista básica si falla la carga. Para actualizar murales anteriores hay que volver a colocarlos. Pendiente de pruebas visuales y de rendimiento en el juego.

## [2.2.0-review.1.dev.15]

Versión de desarrollo, no publicada. El visor AF-C ya no confirma el enfoque si pierde el sujeto o si el seguimiento se retrasa. AF-S y MF respetan la distancia confirmada por el servidor y el valor cero se procesa como infinito. Un fallo del archivo HD ya no impide iniciar el complemento ni entregar la copia básica. Se avisa al jugador y una nueva escritura repone las miniaturas ausentes.

## [2.2.0-review.1.dev.14]

Versión de desarrollo, no publicada. Extrae el ciclo de vida de lectura del medidor del visor a un estado puro y comprobable, mantiene una sola lectura en vuelo, invalida respuestas al salir del visor y conserva el reintento con espera tras un fallo. El enfoque AF-S/AF-C usa ahora un estado de foco comprobable en producción para bloquear la primera distancia válida y volver a infinito tras pérdidas continuas. La documentación delimita que la previsualización omite grano, viñeta y Optics.applyLensEffects, y sigue sin ser un postprocesado GPU completo.

## [2.2.0-review.1.dev.13]

Versión de desarrollo, no publicada. El visor reutiliza PhotoProfile para la exposición, el balance de blancos, la curva de lente y la película en su muestra de 160×96, omite grano y viñeta en esa ruta ligera y deriva el tinte HUD de las mismas ganancias de balance de blancos. Las respuestas obsoletas del medidor se descartan y los fallos vuelven a intentarse tras una breve espera. Amplía las pruebas de previsualización y del almacén de activos Paper, incluidos los tres tamaños de miniatura y la revisión SHA-256. Esta ruta sigue siendo una previsualización de baja frecuencia, no un postprocesado GPU completo, y requiere validación visual en Minecraft 26.3.

## [2.2.0-review.1.dev.9]

Versión de desarrollo, no publicada. Aunque falle el cierre del búfer de profundidad GPU, la captura restablece el estado de lectura y notifica la ruta de profundidad alternativa para que una excepción de recursos no bloquee las siguientes fotografías.

## [2.2.0-review.1.dev.8]

Versión de desarrollo, no publicada. Ajusta el enfoque AF-C para conservar la última distancia válida cuando una muestra de rayo falla de forma transitoria, evitando que el visor salte momentáneamente a infinito.

Este proyecto sigue [Semantic Versioning](https://semver.org/).

## [2.2.0-review.1.dev.7]

Versión de desarrollo, no publicada. Corrige la propiedad del búfer de profundidad asíncrono cuando falla el envío y copia el vector de cámara antes de la lectura diferida. Las pruebas de profundidad llaman ahora al selector usado por la producción. Phase 7 añade estabilización de AF-C, bloqueo de AF-S, una capa ligera de previsualización de exposición y balance de blancos en el visor, recuperación del medidor después de un fallo y revisión local a 1×/2×/4×/8×. Las ayudas del visor son HUD y no se escriben en la fotografía final.

## [2.2.0-review.1.dev.6]

Versión de desarrollo, no publicada. Phase 6D corrige la lectura de profundidad GPU para copiar directamente el adjunto de profundidad del `RenderTarget` 26.3, valida formatos y valores anómalos y conserva la profundidad de rayos capturada en el mismo instante como fallback. La ruta de成片 usa hasta 480 píxeles de ancho de profundidad con reconstrucción sensible a discontinuidades y protección de primer plano. `Optics.focus` reutiliza direcciones de muestreo y pesos de apertura precalculados. No afirma mejoras de FPS ni sustituye la validación visual en juego.

## [2.2.0-review.1.dev.5]

Versión de desarrollo, no publicada. Mejora el revelado de profundidad con un modelo de círculo de confusión normalizado por resolución, muestreo en varios niveles, protección de bordes entre primer plano y fondo y un núcleo de apertura de seis palas con preservación moderada de altas luces. Añade una corrección óptica pequeña y determinista para distorsión y aberración cromática fuera del eje. No introduce CUDA/OptiX, no cambia el protocolo y no afirma mejoras de rendimiento sin mediciones en el juego.

## [2.2.0-review.1.dev.4]

Versión de desarrollo, no publicada. Añade una ruta opcional de profundidad del cliente basada en el `RenderTarget` de la misma captura. Reduce la profundidad a 41×25, la lee de forma asíncrona y la convierte con la matriz de proyección capturada; si el dispositivo o el formato no están disponibles, conserva la muestra dispersa por rayos. No realiza una lectura completa síncrona del búfer GPU ni afirma mejoras de rendimiento sin mediciones.

## [2.2.0-review.1.dev.3]

Versión de desarrollo, no publicada. Unifica la profundidad dispersa del cliente y la profundidad del renderizador Paper como distancia positiva sobre el eje de la cámara. Mantiene la comparación de oclusión de terreno y entidades en la misma semántica, reconstruye la distancia real de los rayos para la iluminación y conserva cielo y profundidades no válidas como infinito. Añade aserciones mínimas de óptica. La ruta de profundidad GPU de Phase 6B aún no está incluida.

## [2.2.0-review.1.dev.2]

Versión de desarrollo, no publicada. Fotografías murales sin marco con ancho y alto ajustables, visor de la imagen maestra en Java y ampliación por zonas sin mod. Paper descarta chunks fuera del campo visual antes de copiarlos. Actualiza el paquete de CraftEngine para incluir la fuente del mural.

## [2.2.0-review.1.dev.1]

Compilación de desarrollo, no publicada. R abre el panel o los diales del visor en Java; soltar al editar no dispara. Añade perfiles de escena, proyección a resolución completa para teleobjetivos y muestreo de 496×448 en Paper con una imagen independiente para murales. El mapa sigue siendo de 128×128.

## [2.2.0-review.1] - 2026-12-19

Primera versión preliminar de Golden Carrot para Minecraft Java 26.3, Java 25 y protocolo 6. No es una versión estable y aún no se ha probado en un servidor de juego.

- Añade cámaras, objetivos, filtros, películas y mobiliario de estudio mediante CraftEngine 26.11. Paper requiere el paquete de contenido de CraftEngine de esta misma versión.
- Incorpora visor electrónico, enfoque, medición, balance de blancos y revelado digital en Java; iluminación de estudio, ráfagas, larga exposición, doble exposición y HDR simulados en Paper.
- Incluye negativos, álbumes paginados, exposiciones y consentimiento para retratos de grupo con trípode. Refuerza la validación de cámaras y la recuperación de entregas.
- Antes de actualizar, guarda una copia del mundo, `cameras.db` y `security.yml`. Consulta la [guía de instalación](docs/GUIDE.md).

## [2.2.0-beta.1] - 2026-11-04

- Compatibilidad inicial con Minecraft Java 26.3 en Paper, Fabric, Forge y NeoForge.
- Actualización a Java 25, Gradle 9.6, Fabric Loom 1.17, Forge 66.1.5 y NeoForge 26.3.0.101.
- Migración del cliente al nuevo sistema de extracción de interfaces, pantallas y HUD de Minecraft 26.3.
- Adaptación de la captura al framebuffer administrado por `GameRenderer` y del overlay del catalejo al nuevo `Hud`.
- Migración del registro de payloads Fabric a las direcciones `serverbound` y `clientbound`.
- Paquete de recursos actualizado al formato 97.1.
- El protocolo Minemories 6 y los datos persistentes del plugin permanecen sin cambios.

## [2.1.0] - 2026-11-03

- Nuevos clientes para Forge 61.2.4 y NeoForge 21.11.48 en Minecraft 1.21.11.
- Núcleo cliente compartido entre Fabric, Forge y NeoForge para mantener idénticas la captura, la cola, la edición Instax y el protocolo.
- Migración del cliente Fabric a los mappings oficiales de Mojang.
- Canal `minemories:control` opcional en los tres loaders: permite servidores sin plugin y detecta Paper automáticamente cuando está disponible.
- Corregida la negociación de red de Forge con servidores Paper/vanilla.
- Añadido un bombeo de respaldo para que las transferencias fragmentadas no dependan únicamente del evento de tick del loader.
- Recursos y metadatos del paquete integrados en Fabric, Forge y NeoForge.
- Paquete de recursos actualizado con `min_format` y `max_format` para Minecraft 1.21.11.
- Diagnóstico cliente para fallos de autorización, preparación e interrupción de transferencias.
- Publicación, CI, documentación y artefactos de release ampliados para los tres loaders.

## [2.1.0-beta.2] - 2026-11-03

- Corregida la negociación de red de Forge con servidores Paper/vanilla.
- Añadido un bombeo de respaldo para que las transferencias fragmentadas no dependan únicamente del evento de tick del loader.
- Recursos y metadatos del paquete integrados en Fabric, Forge y NeoForge.
- Paquete de recursos actualizado con `min_format` y `max_format` para Minecraft 1.21.11.
- Diagnóstico cliente para fallos de autorización, preparación e interrupción de transferencias.

## [2.1.0-beta.1] - 2026-11-01

- Nuevo cliente para Forge 61.2.4 en Minecraft 1.21.11.
- Nuevo cliente para NeoForge 21.11.48 en Minecraft 1.21.11.
- Núcleo cliente compartido entre Fabric, Forge y NeoForge para mantener idénticas la captura, la cola, la edición Instax y el protocolo.
- Migración del cliente Fabric a los mappings oficiales de Mojang.
- Canal `minemories:control` opcional en los tres loaders: permite servidores sin plugin y detecta Paper automáticamente cuando está disponible.
- Publicación, CI, documentación y artefactos de release ampliados para los tres loaders.

## [2.0.1] - 2026-11-01

- La sesión de captura Fabric permite ahora 15 minutos para revisar y editar una Instax.
- El tiempo de edición puede configurarse entre 60 segundos y 2 horas con `camera.capture-session-seconds`.
- Las sesiones pendientes se invalidan al desconectarse el jugador.

## [2.0.0] - 2026-10-29

- Protocolo 6 coordinado entre Fabric y Paper.
- El pie de foto se convierte en el nombre de la Instax impresa, con limpieza y límite seguro.
- Fuente mural 512×512 sin marco Instax generada y cuantizada por Fabric.
- Variantes temporales 256×256, 384×384 y 512×512 preparadas fuera del hilo principal.
- Ampliaciones 2×2, 3×3 y 4×4 con exactamente 4, 9 o 16 papeles.
- Murales continuos sin el borde decorativo de la Instax original.
- Piezas numeradas por fila y columna que heredan el título de la fotografía.
- Duplicación registrada de Instax 1×1 con un mapa vacío; cada copia conserva su propio derecho de ampliación.
- Fuente compartida mientras exista una Instax original y eliminación automática al consumirse la última.
- Las copias exactas obtenidas por exploits comparten el mismo registro y no crean derechos adicionales.

## [1.0.0] - 2026-10-29

- Primera implementación Fabric y Paper para Minecraft 1.21.11.
- Captura mediante F2, modo HUD limpio y previsualización.
- Pie de foto, coordenadas opcionales y copia local.
- Tickets de subida ligados a la sesión Paper.
- Límites de cuerpo, dimensiones, píxeles, concurrencia, cooldown y cuota global.
- Validación y reencodificación de imágenes.
- Publicación por webhook con menciones desactivadas.
- Integraciones opcionales con AuthMe, FastLogin y DiscordSRV.
- Bloqueo persistente por UUID y comandos administrativos.
- Cámara y rollos crafteables con álbum transferible entre jugadores.
- Durabilidad inicial de 64, reparación en yunque con oro, Irrompibilidad y Reparación.
- Sonido de obturador, flash visible, modelos normal/roto y paquete de recursos.
- Miniaturas persistentes en SQLite y visor de álbum en Fabric.
- Identidades HMAC con revisiones atómicas para detectar copias duplicadas.
- Captura híbrida `AUTO`: framebuffer real con Fabric y render de perspectiva desde Paper sin mod.
- Impresiones estilo Instax en mapas persistentes, renombrables mediante yunque.
- Cola de un solo render activo, distancia acotada y uso exclusivo de chunks ya cargados.
- Publicación automática opcional en Discord para fotografías tomadas sin cliente Fabric.
- Generación de la Instax en Fabric con reescalado progresivo, tramado y paleta exacta de mapas.
- Transferencia de la impresión como 16 KiB de índices validados para evitar reescalado y cuantización en Paper.
- Instax de un solo mapa con reescalado Lanczos en color lineal, enfoque moderado y tramado bidireccional.
- Área fotográfica de 124×112 píxeles, conservando el mapa pixel art de 128×128 como fallback sin mod.
- Vista previa exacta Original/Instax y editor en vivo exclusivamente del lado Fabric.
- Presets Suave, Equilibrado y Nítido; filtro bicúbico/Lanczos y controles de enfoque, contraste, saturación y tramado.
- Ajustes Instax persistentes por cliente y captura inmutable de esos valores al entrar en la cola.
- Acceso directo `Editar Instax` desde la previsualización fotográfica.
- Apuntado continuo con pose vanilla de catalejo visible en tercera persona.
- Disparo Fabric con clic izquierdo, sin zoom ni marco; disparo alternativo al soltar y cancelación agachado.
- Migración automática de cámaras existentes a la nueva base de catalejo sin perder identidad ni desgaste.
- Protocolo 5 coordinado entre Fabric y Paper.
- Fuente Instax de 256×256 generada por Fabric para ampliaciones 2×2.
- Ampliación en mesa de cartografía: una fotografía y cuatro papeles entregan cuatro mapas distintos.
- Duplicación vanilla independiente de cada cuadrante en la mesa de cartografía.
- Rollos de 12 exposiciones fabricados con cuatro mapas vacíos.
- Selección de canal por ID al publicar mediante el bot de DiscordSRV.

[2.1.0]: https://github.com/Becerritoo/Minemories/releases/tag/v2.1.0
[2.2.0-review.1]: https://github.com/GoldenCarrotMCS/Minemories/releases/tag/v2.2.0-review.1
[2.2.0-beta.1]: https://github.com/Becerritoo/Minemories/compare/v2.1.0...v2.2.0-beta.1
[2.0.1]: https://github.com/Becerritoo/Minemories/releases/tag/v2.0.1
[2.1.0-beta.2]: https://github.com/Becerritoo/Minemories/compare/v2.1.0-beta.1...v2.1.0-beta.2
[2.1.0-beta.1]: https://github.com/Becerritoo/Minemories/compare/v2.0.1...v2.1.0-beta.1
[2.0.0]: https://github.com/Becerritoo/Minemories/releases/tag/v2.0.0
[1.0.0]: https://github.com/Becerritoo/Minemories/releases/tag/v1.0.0



