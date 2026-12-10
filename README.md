# DUAL Vector

App de **dibujo vectorial** (ilustración) para Android, hermana de DUAL Draw y DUAL Motion. Funciona en **dos
teléfonos que trabajan como uno** (como DUAL Motion) o en **una sola pantalla** (teléfono o tableta), con los
dedos, con **mouse** o con **lápiz / tableta de dibujo**.

Al abrirla se elige el modo (y se cambia en ☰ › Cambiar modo):

- **Principal**: herramientas, colores, inspector, alinear, trazados, capas y la página en chico.
- **Extendido**: la mesa de dibujo a pantalla completa.
- **Una sola pantalla**: todo junto.

Con dos teléfonos, los dos deben estar en el mismo WiFi (o uno compartiendo internet al otro).

**Descarga:** el último `DualVector.apk` en [Releases](https://github.com/edoloco/dual-vector/releases).

## Lo principal

- Pluma Bézier, subselección de nodos y manillas, lápiz, línea, rectángulo, óvalo, pincel, cubo, bote de tinta,
  cuentagotas, borrador y transformación libre (el mismo motor de DUAL Motion).
- **Inspector**: posición X/Y, ancho y alto exactos (con o sin proporción), giro en grados, voltear.
- **Alinear** (izquierda, centro, derecha, arriba, medio, abajo) y **repartir**; con una sola cosa, a la página.
- **Trazados**: unir, intersecar, perforar y dividir.
- **Capas** con ojo, candado y modo contorno; **grupos** (son símbolos gráficos: pasan a DUAL Motion listos para animar).
- **Página** de cualquier tamaño, **cuadrícula** con imán y **reglas** con la posición del puntero.
- Importar imágenes para calcar.

## Mouse, lápiz y teclado

| Entrada | Qué hace |
|---|---|
| Rueda | Acercar / alejar donde está el puntero |
| Mayús + rueda, rueda lateral | Mover la vista |
| Botón del medio o espacio + arrastrar | Mover la vista |
| Clic derecho | Menú de contexto (copiar, pegar, agrupar, unir…) |
| Lápiz: punta de goma | Borra mientras toca |
| Lápiz: botón lateral | Mover la vista |
| V A Q P Y N R O B K S I E H | Herramientas |
| Ctrl+Z / Ctrl+Y | Deshacer / rehacer |
| Ctrl+C / X / V / D | Copiar / cortar / pegar / duplicar (Ctrl+Mayús+V pega en el mismo lugar) |
| Ctrl+A, Supr, Esc | Elegir todo, borrar, soltar |
| Ctrl+G / Ctrl+Mayús+G | Agrupar / desagrupar |
| Flechas (Mayús = ×10) | Mover lo elegido de a 1 px |
| Ctrl+S / Ctrl+O / Ctrl+E | Guardar / abrir / exportar a DUAL Motion |
| Ctrl++ / Ctrl+− / Ctrl+0 / Ctrl+1 | Zoom / ver la página / 100 % |

## Pasar a DUAL Motion

El dibujo se guarda en `.dvx` y se exporta a `.dmo` (botón verde **→ DUAL Motion**). Es el mismo documento por
dentro: nada se convierte ni se pierde. Tres formas:

1. **Capas como capas**: cada capa del dibujo es una capa de la animación.
2. **Capas a fotogramas**: cada capa visible es un fotograma clave (de la de abajo a la de arriba).
3. **Todo en un símbolo**: el dibujo entero queda en un símbolo gráfico, listo para moverlo o interpolarlo.

También exporta **SVG** y **PNG**, y abre archivos `.dmo` (toma el primer fotograma de cada capa).
