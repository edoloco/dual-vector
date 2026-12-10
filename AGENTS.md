# DUAL Vector — guía para IAs (y personas) que trabajan en este repositorio

Responde y comenta siempre **en español** (el dueño escribe en español, a menudo desde el teléfono).
Actualiza este archivo con cada cambio que mueva piezas.

## Qué es

App de **ilustración vectorial** para Android, inspirada en la forma de dibujar de los programas de ilustración de
los 2000 (y en cómo esos dibujos pasaban a la animación). El nombre de ningún programa comercial aparece en la
interfaz: es la inspiración, no la marca. Hermana de DUAL Draw (`cl.dualdraw`) y DUAL Motion (`cl.dualmotion`).

Tres modos, como DUAL Motion (se elige al abrir la primera vez; ☰ › Cambiar modo):

| Papel | Qué muestra |
|---|---|
| **Principal** (`view`) | Encabezado, herramientas, el panel completo (color, inspector, alinear, trazados, capas, página) y el **navegador** (la página en chico; tocarlo = ver toda la página en la mesa). |
| **Extendido** (`edit`) | **La mesa** a pantalla completa, con una botonera chica (↶ ↷ ⤢ ⧉ ✕). Mouse, lápiz y teclado funcionan aquí. |
| **Una sola pantalla** (`solo`) | Todo junto (teléfono o tableta, de lado o parado). |

## Reglas que no se rompen

1. **Paquete `cl.dualvector`**: no cambiarlo.
2. **Java, sin AndroidX ni librerías externas.** `minSdk 28`, `targetSdk 34`, AGP 8.5.2.
3. **Cada envío a `main` compila y publica** `DualVector.apk` en Releases (`.github/workflows/build.yml`).
   Antes de subir: `git fetch` + `rebase` sobre `main`. Cambios solo en `.md` no publican.
4. La llave `app/debug.keystore` es fija (la misma de ChronOS y DUAL Motion).
5. Textos para el usuario en español de Chile, cortos. Comentarios del código en español.
6. **El documento es el de DUAL Motion.** `MDoc`, `DocIO`, `Render`, `Fill`, `Brush`, `State`, `Images`,
   `GifReader`, `ColorMixer`, `Ui`, `Crash` y `StageView` son copias de DUAL Motion (paquete cambiado). Si se
   cambia el formato de las figuras o de las capas aquí, hay que cambiarlo igual allá (y al revés): la
   compatibilidad con DUAL Motion depende de que el JSON sea el mismo.

## Mapa del código (`app/src/main/java/cl/dualvector/`)

- `VectorActivity` — la pantalla: encabezado (☰, abrir, guardar, ↶ ↷, zoom, **→ DUAL Motion**), herramientas
  (izquierda de lado / abajo parado), la mesa y el panel (trazo y relleno con paleta y mezclador, opciones de la
  herramienta, **inspector** X/Y/An/Al con proporción, giro y voltear, **alinear/repartir**, **trazados**, orden y
  grupos, **capas**, **página** y guías). Barra de estado con la posición del puntero. Atajos de teclado en
  `dispatchKeyEvent` (no actúan si hay un campo de texto con el foco). Guardado de recuperación en
  `files/actual.json` (2 s después de cada cambio y al salir). Implementa `StageView.Host`.
- `StageView` — la mesa de DUAL Motion más (sección "DUAL Vector" al final):
  - Mouse: rueda = zoom en el puntero (`zoomAt`), Mayús+rueda = mover; botón del medio, botón del lápiz o espacio =
    mover la vista (`pointerGesture`); clic derecho = `host.context`; puntero según herramienta
    (`onResolvePointerIcon`); `onHoverEvent` manda la posición (`host.hover`) y marca las reglas.
  - Lápiz: la goma (`TOOL_TYPE_ERASER`) cambia a Borrador solo mientras toca (`savedTool`).
  - Cuadrícula e imán (`snapped`: pluma, línea, rectángulo, óvalo, subselección) y reglas (`drawGuides`).
  - Órdenes sobre lo elegido: `selectionBounds`, `transformSelection(Matrix)` (un solo deshacer, orden `set`;
    los símbolos solo se mueven, las imágenes quedan derechas), `setSelectionBox`, `rotateSelection`,
    `flipSelection`, `nudge`, `align(0..7)`, portapapeles (`copySelection`, `cutSelection`, `paste`, `duplicate`),
    `selectAll`.
  - `pathOp`: unir / intersecar / perforar / dividir con `Path.op`; el resultado vuelve a figura con `fromPath`
    (`Path.approximate` → RDP → nodos con curva suave salvo en esquinas de más de 28°; contornos extra = huecos
    `Shape.sub`). Va con la orden `replace` (un solo deshacer).
- `Files` — `.dvx` (ZIP: `dvx.txt` + `documento.json` + `imagenes/`), abrir `.dvx`/`.dmo`/JSON, **exportar a
  DUAL Motion** (`forMotion`: 0 capas como capas, 1 capas a fotogramas, 2 todo en un símbolo con el registro al
  centro de la página), PNG (`render`, ×2) y SVG.
- `Svg` — SVG con los trazados Bézier tal cual, capas como `<g>`, la pose de la capa como `matrix`, símbolos como
  grupos anidados, imágenes en base64.
- `Updater` — como en DUAL Motion, con `edoloco/dual-vector` y `DualVector.apk`.

## Dos teléfonos (igual que DUAL Motion)

- `Net` (TCP 47840 + anuncio UDP 47841, "DUALVECTOR"; puertos distintos de ChronOS y DUAL Motion) y `LinkService`
  (servicio en primer plano; atiende `dvShow`, `moUpdate`, `moImg`/`moImgReq`; lo demás a la pantalla).
- El **extendido es dueño del documento**: aplica cada orden (`applyHere`: las de `MDoc` más `page {w,h}`) y la
  reenvía `{t:"dv", op…}`; el principal aplica las mismas en el mismo orden (misma pila de deshacer). El principal
  pide órdenes con `{t:"dvReq", op…}`. Al conectarse el extendido manda `dvFull {doc}`.
- `dvState` (principal → extendido, 40 ms después de cada `refreshAll` y antes de cada orden o comando):
  `State` + `grid`, `snap`, `rulers`. El principal decide herramienta, colores, capa y grupo abierto.
- `dvCmd {c, a:[…]}`: órdenes sobre la mesa (lo elegido vive allá): `align`, `pathOp`, `setSelectionBox`,
  `rotateSelection`, `flipSelection`, `nudge`, portapapeles, `orderSelection`, `convertToSymbol`, `breakApart`,
  `fit`, `zoomBy`… (`VectorActivity.cmd` / `runCmd`; NaN viaja como null).
- Extendido → principal: `dvSel {n, b:[l,t,r,b], sc, fc, sw}` (inspector y colores), `dvPick` (cuentagotas),
  `dvHover {x,y}` (cada 80 ms, barra de estado), `dvTool` (tecla en el extendido), `dvEnter`/`dvExit` (doble
  toque en un grupo: lo decide el principal), `dvMenu` (☰ en la mesa), `dvVis {on}`.
- Mesa a la vista: el principal manda `dvShow` al abrirse (y lo repite 2 veces) y `dvHide` al irse a segundo
  plano (no al abrir un selector de archivos: `keepStage`). `dvQuit` cierra los dos.
- Archivos e imágenes se eligen en el principal: la imagen viaja con `Images.sendFile` antes de `imgAdd`; abrir
  un archivo manda la orden `load` (se puede deshacer). Guardar y exportar se hacen en el principal (tiene la
  copia sincronizada del documento). El guardado de recuperación lo hace el dueño (extendido o solo).

## Grupos = símbolos

En DUAL Vector "Agrupar" crea un **símbolo gráfico** (`toSym`) y "Desagrupar" lo separa (`breakApart`). Así un
grupo llega a DUAL Motion como símbolo, listo para interpolarlo o animarlo por dentro. Doble toque con la flecha
entra a editarlo en el lugar.

## Pendiente (ideas)

- Varias páginas por documento (cada una como escena de DUAL Motion).
- Texto, degradados, trazos punteados y puntas de flecha (requieren ampliar `MDoc.Shape` en las dos apps).
- Presión del lápiz en el pincel.
- Importar SVG.
