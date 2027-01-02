<p align="center"><img src="docs/icon.png" width="112" alt=""></p>

# FFPR Recomp

[English](README.md) · **Español**

Versión no oficial para **Android** de los seis **Final Fantasy Pixel Remaster** (los de PC, de Steam). La app recompila el código
de cada juego a ARM64 en el propio aparato y hace para el juego lo que haría Windows: ventanas, archivos, hilos, sonido, mandos y
Direct3D 11 sobre Vulkan. Dentro no hay Windows, ni Wine, ni Box64.

> **Aviso legal.** Proyecto de aficionados sin ánimo de lucro, **sin relación con Square Enix ni respaldado por ella**. *FINAL
> FANTASY* es una marca de Square Enix y los juegos son © Square Enix. Ni este repositorio ni sus versiones contienen archivos,
> código, gráficos, música ni textos de los juegos. Para jugar hace falta **tu propia copia** de PC de cada uno. No compartas tu
> instalación: los archivos de los juegos son de los juegos.

## Estado

Alfa. Los seis juegos funcionan: mapas, menús, combates, tiendas, partidas, sonido, escenas de la historia y finales. Un programa de
pruebas los ha recorrido sitio por sitio, 3131 sitios y 1107 combates, y ha lanzado una a una sus 4598 escenas de la historia: 3657
llegaron al final, las demás se cortaron antes o necesitan lo que pasa antes en la historia, y ninguna cerró el juego. Nadie ha jugado
todavía uno entero de principio a fin.

Se ha probado en un solo aparato, una AYN Thor (Snapdragon 8 Gen 2, Android 13), con las versiones de Steam de diciembre de 2026: la
1.2.0, y la 1.2.1 del VI. Allí los seis van a 60 imágenes por segundo en 1080p y tardan unos 20 segundos en llegar al título (el V, 30,
por su propia animación de entrada).

Lo que cambia en cada versión está en [`CHANGELOG.md`](CHANGELOG.md), en inglés. Las notas de cada versión llevan también el español.

## Jugar

Hace falta Android 10 o posterior, un procesador ARM de 64 bits y Vulkan 1.1.
Cada juego tiene que ser la versión 1.2.0 (el VI, la 1.2.1): con una copia más antigua la app avisa, y el juego se cierra al empezar.
Solo se ha visto funcionar con gráficas Adreno: en las que no leen las texturas comprimidas de PC, como las PowerVR, los juegos ahora
deberían abrirse, gastando más memoria.

1. Instala `FFPR-Recomp-VERSIÓN.apk`, de la
   [última versión](https://github.com/ElKiro1311/ffpr-recompiled/releases/latest).
2. Copia la carpeta de tu instalación de PC al aparato, a una tarjeta o a un USB: la que tiene `FINAL FANTASY….exe` junto a su
   carpeta `_Data`. Cada juego ocupa entre 0,4 y 1 GB.
3. Abre la app, toca **Añadir un juego** y elige esa carpeta. Si lo prefieres, cópiala por USB directamente en
   `Android/data/org.ffpr.android/files/games/CUALQUIER_NOMBRE/`.
4. Toca el juego. La primera vez tarda más: la app recompila el código y guarda el resultado, unos 90 MB por juego.

Una sola app lleva los seis juegos. Si solo tienes uno, añade solo ese.

**Accesos directos.** **Crear acceso directo**, junto a cada juego, lo pone en la pantalla de inicio: de *FF1PR Recomp* a
*FF6PR Recomp*, cada uno con el dibujo que trae tu propia copia. Un lanzador de juegos también puede abrir uno directamente:

```sh
am start -n org.ffpr.android/.Launcher --es play "FINAL FANTASY IV"
```

**Partidas.** **Traer partidas de PC** toma la carpeta `Documentos\My Games\FINAL FANTASY … PR` de tu PC y guarda en otra carpeta,
al lado, las que hubiera en el aparato. **Copiar partidas a una carpeta** es el camino de vuelta. Hazlo antes de desinstalar la app:
Android borra con ella sus juegos y sus partidas.

**Partidas anteriores.** Con **Guardar copias de las partidas** activado, la app copia las partidas de un juego al abrirlo, antes de que
el juego empiece, y cuando pasas a otra app o el aparato se duerme, si algo ha cambiado. Si sales por el menú del propio juego, la copia
se hace la próxima vez que lo abras. Quedan las 10 últimas copias y, antes de esas, una por cada uno de 10 días: suelen ocupar menos de
medio megabyte cada una. **Volver a partidas anteriores** recupera una de ellas, y antes copia las de ahora. Las copias están en
`saves kept`, en la carpeta de partidas y ajustes de cada juego. RecompLauncher no las ve, y al desinstalar la app también se borran.
Con menos de 64 MB libres no se hace ninguna copia ni se puede volver atrás.

**Partidas en la nube.** Con [RecompLauncher](https://recomplauncher.com) en el mismo aparato, sus partidas en la nube funcionan sin
configurar nada: la app lleva la «puerta de partidas» de RecompLauncher, que deja solo a RecompLauncher (comprueba su nombre y su
firma) copiar las partidas de los seis juegos, y nada más, mientras no hay ningún juego abierto.

**Logros.** La app guarda en el aparato los logros de los seis juegos, avisa cuando consigues uno y los enseña con tu progreso en
**Logros**. Las metas son las del propio juego. Con una partida traída de un PC, los que la partida demuestra llegan al
cargarla o tras su siguiente escena. Lo que solo contaba Steam, los monstruos derrotados y (del I al III) los guiles, empieza de cero.
Desinstalar la app los borra, y **Copiar partidas a una carpeta** no se los lleva.

**Controles.** Los mandos funcionan, y los juegos dibujan los botones del que uses. Sin mando aparece uno en la pantalla, y los
menús se pueden tocar: el primer toque elige y el segundo acepta.

**Modo de dos pantallas.** En un aparato con dos pantallas propias, como la AYN Thor, se activa con el interruptor que hay encima de la
lista de juegos. La otra pantalla enseña entonces el mapa del sitio con sus puertas y
tiendas, tu grupo, los objetos con lo que hacen, los enemigos con su vida durante un combate y las ayudas del juego, que se cambian
con un toque. **Ocultar** la cierra hasta que vuelvas al juego. Viene apagado. Una tele o un monitor siguen copiando el
juego.

**Guía.** Con el modo de dos pantallas activado, el interruptor **Guía** que sale debajo añade una guía a la otra pantalla. Conoce
los juegos de abajo; con los demás no cambia nada. Cuenta los cofres que quedan donde estás y los enseña en el mapa si se lo
pides. Si te atascas da primero una pista, y la respuesta solo si vuelves a preguntar. También recuerda lo que encontraste en los
lugares que dejaste atrás, y en cuáles hay enemigos que nunca has vencido. Desde Final Fantasy II avisa antes de que algo se pierda para siempre: dónde, hasta cuándo
y qué se pierde con ello. Dice cuánto falta para cada logro. Sigue el juego por su cuenta, no nombra nada que no hayas visto si no se lo pides, y en
sus ajustes eliges cuánto enseña. No usa la red. Viene apagada.

- I: 249 cofres y 37 pistas.

- II: 234 cofres, 21 avisos y 63 pistas.

- III: 367 cofres, 77 cosas ocultas, 19 avisos y 83 pistas.

- IV: 342 cofres, 54 cosas ocultas, 15 avisos y 81 pistas.

- V: 216 cofres, 45 cosas ocultas, 47 avisos y 122 pistas.

- VI: 214 cofres, 50 cosas ocultas, 61 avisos y 172 pistas.

**Ajustes.** Si el aparato se calienta, **Menos resolución** ayuda un poco. Si su controlador de Vulkan da problemas, la app puede usar
uno que importes: un `.zip` de Adrenotools o un `.so`. **Letra ancha japonesa** usa la letra japonesa del juego (un 60–70 % más ancha)
en inglés, francés, italiano, alemán, español y portugués. **Toques en la guía**, debajo del interruptor **Guía**, hace que lo que tocas
allí responda con una vibración, o con ella y el sonido de los menús del propio juego. Ambos están apagados hasta que elijas algo.

Los juegos siguen el idioma del aparato, entre los doce que tienen. La app está en inglés y en español.

## Problemas conocidos

- Probado en un solo aparato. Se agradecen avisos de otros, sobre todo de los que no llevan gráficos Adreno.
- Sin Steam Cloud, y los logros que consigues aquí no llegan a Steam. Las partidas en la nube de RecompLauncher sí funcionan.
- La lista de partidas lee las fechas guardadas en un PC con el día primero y las pasa al texto que el juego escribe en
  inglés de Estados Unidos (la región sigue siendo esa). Si el día y el mes son dudosos (los dos de 12 o menos), decide con
  la fecha del archivo de la partida, o con las otras partidas de su carpeta, y si no se puede saber enseña la fecha del archivo.
  Un aparato puesto en español de México, Argentina y otros países que escriben el día primero no añade «a. m.» ni «p. m.»,
  pero normaliza igualmente las fechas cargadas a AM/PM. La partida está bien.

## Más

Cómo compilarla, cómo funciona por dentro y los créditos están en el [README en inglés](README.md#building). El código de este proyecto
tiene licencia MIT ([`LICENSE`](LICENSE)); no cubre nada de Square Enix. La app lleva además, sin cambios, la puerta de partidas
de RecompLauncher (`RecompSaveDoor.java`, de elripalda), con licencia GNU GPL 3.0; por ese archivo, el APK entero se reparte bajo la
GPL 3.0, y todo su código está en este repositorio. Sale de
**[No, I'm not a Human for Android](https://github.com/zwaetschge/no-im-not-a-human-android)**, de zwaetschge.

Para avisar de un problema, abre un [aviso aquí](https://github.com/ElKiro1311/ffpr-recompiled/issues), en español o en inglés: di qué
aparato y qué juego, y adjunta lo que guarda **Exportar registro**.
